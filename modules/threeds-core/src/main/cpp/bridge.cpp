// A small Libretro host for the Azahar 3DS core.
// One native thread owns the core and its OpenGL context, and draws straight to the window.
#include <jni.h>
#include <EGL/egl.h>
#include <GLES3/gl32.h>
#include <aaudio/AAudio.h>
#include <android/log.h>
#include <android/native_window_jni.h>
#include <dlfcn.h>
#include <sys/uio.h>
#include <unistd.h>
#include <algorithm>
#include <atomic>
#include <chrono>
#include <condition_variable>
#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <map>
#include <mutex>
#include <stdexcept>
#include <string>
#include <thread>
#include <vector>
#include "libretro.h"

namespace {
using Clock = std::chrono::steady_clock;

std::mutex lock;
std::condition_variable changed;
std::thread worker;
ANativeWindow* window = nullptr;
bool windowNew = false, windowBusy = false, quit = false, paused = false, compatible = false;
// Found by name, so it loads whether or not Android unpacks the app's libraries.
const std::string corePath = "libazahar_libretro.so";
std::string failure, romPath, systemDir, saveDir;

std::atomic<int> buttons{0}, stickX{0}, stickY{0}, touchX{0}, touchY{0}, rect[4];
std::atomic<bool> touching{false}, unlimited{false}, muted{false}, ready{false}, ended{false};
std::atomic<float> speed{0}, busy{0}, aspect{400.f / 480.f};

std::map<std::string, std::string> options;
retro_hw_render_callback hardware{};
retro_system_av_info av{};
bool graphicsAsked = false, shutdownAsked = false;
EGLDisplay display = EGL_NO_DISPLAY;
EGLConfig config;
EGLContext context = EGL_NO_CONTEXT;
EGLSurface offscreen = EGL_NO_SURFACE, screen = EGL_NO_SURFACE;
GLuint framebuffer = 0;
unsigned bufferSize[2] = {0, 0}, frame[2] = {0, 0};
AAudioStream* audio = nullptr;
long audioFrames = 0;

std::mutex logLock;
FILE* logFile = nullptr;
long logged = 0;

void writeLog(int priority, const char* format, va_list arguments) {
    char line[1024];
    vsnprintf(line, sizeof line, format, arguments);
    __android_log_write(priority, "ThreeDs", line);
    std::lock_guard<std::mutex> guard(logLock);
    if (!logFile || logged > 400000) return;
    const auto length = strlen(line);
    logged += fprintf(logFile, "%s%s", line, length && line[length - 1] == '\n' ? "" : "\n");
    fflush(logFile);
}
void note(const char* format, ...) {
    va_list arguments;
    va_start(arguments, format);
    writeLog(ANDROID_LOG_INFO, format, arguments);
    va_end(arguments);
}
void logCore(retro_log_level level, const char* format, ...) {
    if (level == RETRO_LOG_DEBUG) return;
    va_list arguments;
    va_start(arguments, format);
    writeLog(level == RETRO_LOG_ERROR ? ANDROID_LOG_ERROR : level == RETRO_LOG_WARN ? ANDROID_LOG_WARN
        : ANDROID_LOG_INFO, format, arguments);
    va_end(arguments);
}

uintptr_t getFramebuffer() { return framebuffer; }
retro_proc_address_t getProc(const char* name) {
    if (auto address = eglGetProcAddress(name)) return address;
    return reinterpret_cast<retro_proc_address_t>(dlsym(RTLD_DEFAULT, name));
}

void openGraphics() {
    display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    const EGLint attributes[] = {EGL_RENDERABLE_TYPE, 0x0040, EGL_SURFACE_TYPE, EGL_WINDOW_BIT | EGL_PBUFFER_BIT,
        EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8, EGL_BLUE_SIZE, 8, EGL_NONE};
    EGLint count = 0;
    if (!eglInitialize(display, nullptr, nullptr) || !eglBindAPI(EGL_OPENGL_ES_API) ||
        !eglChooseConfig(display, attributes, &config, 1, &count) || !count) {
        throw std::runtime_error("This phone's graphics could not be opened.");
    }
    for (EGLint minor = 2; minor >= 0 && context == EGL_NO_CONTEXT; --minor) {
        const EGLint wanted[] = {EGL_CONTEXT_MAJOR_VERSION, 3, EGL_CONTEXT_MINOR_VERSION, minor, EGL_NONE};
        context = eglCreateContext(display, config, EGL_NO_CONTEXT, wanted);
    }
    const EGLint tiny[] = {EGL_WIDTH, 1, EGL_HEIGHT, 1, EGL_NONE};
    offscreen = eglCreatePbufferSurface(display, config, tiny);
    if (context == EGL_NO_CONTEXT || offscreen == EGL_NO_SURFACE ||
        !eglMakeCurrent(display, offscreen, offscreen, context)) {
        throw std::runtime_error("This phone's graphics could not be started.");
    }
    note("Graphics: %s, %s", glGetString(GL_RENDERER), glGetString(GL_VERSION));
    GLint major = 0, minor = 0;
    glGetIntegerv(GL_MAJOR_VERSION, &major);
    glGetIntegerv(GL_MINOR_VERSION, &minor);
    if (major * 10 + minor < 32) throw std::runtime_error("3DS games need OpenGL ES 3.2, which this phone does not have.");
}

void makeFramebuffer() {
    bufferSize[0] = std::clamp(av.geometry.max_width, av.geometry.base_width, 2048u);
    bufferSize[1] = std::clamp(av.geometry.max_height, av.geometry.base_height, 2048u);
    GLuint color, depth;
    glGenTextures(1, &color);
    glBindTexture(GL_TEXTURE_2D, color);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
    glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
    glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, bufferSize[0], bufferSize[1], 0, GL_RGBA, GL_UNSIGNED_BYTE, nullptr);
    glBindTexture(GL_TEXTURE_2D, 0);
    glGenFramebuffers(1, &framebuffer);
    glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
    glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, color, 0);
    if (hardware.depth || hardware.stencil) {
        glGenRenderbuffers(1, &depth);
        glBindRenderbuffer(GL_RENDERBUFFER, depth);
        glRenderbufferStorage(GL_RENDERBUFFER, GL_DEPTH24_STENCIL8, bufferSize[0], bufferSize[1]);
        glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_STENCIL_ATTACHMENT, GL_RENDERBUFFER, depth);
    }
    if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
        throw std::runtime_error("The picture buffer could not be made.");
    }
}

bool environment(unsigned command, void* data) {
    switch (command) {
        case RETRO_ENVIRONMENT_GET_CAN_DUPE:
        case RETRO_ENVIRONMENT_GET_INPUT_BITMASKS:
            if (data) *static_cast<bool*>(data) = true;
            return true;
        case RETRO_ENVIRONMENT_GET_VARIABLE_UPDATE: *static_cast<bool*>(data) = false; return true;
        case RETRO_ENVIRONMENT_GET_CORE_OPTIONS_VERSION: *static_cast<unsigned*>(data) = 2; return true;
        case RETRO_ENVIRONMENT_GET_LANGUAGE: *static_cast<unsigned*>(data) = RETRO_LANGUAGE_ENGLISH; return true;
        case RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY:
        case RETRO_ENVIRONMENT_GET_CORE_ASSETS_DIRECTORY:
            *static_cast<const char**>(data) = systemDir.c_str(); return true;
        case RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY: *static_cast<const char**>(data) = saveDir.c_str(); return true;
        case RETRO_ENVIRONMENT_GET_LIBRETRO_PATH: *static_cast<const char**>(data) = corePath.c_str(); return true;
        case RETRO_ENVIRONMENT_GET_LOG_INTERFACE: static_cast<retro_log_callback*>(data)->log = logCore; return true;
        case RETRO_ENVIRONMENT_GET_AUDIO_VIDEO_ENABLE: *static_cast<int*>(data) = 3; return true;
        case RETRO_ENVIRONMENT_GET_PREFERRED_HW_RENDER:
            *static_cast<unsigned*>(data) = RETRO_HW_CONTEXT_OPENGLES3; return true;
        case RETRO_ENVIRONMENT_SET_PIXEL_FORMAT: return true;
        case RETRO_ENVIRONMENT_SET_GEOMETRY: av.geometry = *static_cast<retro_game_geometry*>(data); return true;
        case RETRO_ENVIRONMENT_SET_SYSTEM_AV_INFO: av = *static_cast<retro_system_av_info*>(data); return true;
        case RETRO_ENVIRONMENT_SET_HW_RENDER:
        case RETRO_ENVIRONMENT_SET_HW_RENDER | RETRO_ENVIRONMENT_EXPERIMENTAL: {
            auto& request = *static_cast<retro_hw_render_callback*>(data);
            note("Core asks for graphics type %d, version %u.%u", request.context_type, request.version_major, request.version_minor);
            if (request.context_type != RETRO_HW_CONTEXT_OPENGLES3 &&
                request.context_type != RETRO_HW_CONTEXT_OPENGLES_VERSION) return false;
            request.get_current_framebuffer = getFramebuffer;
            request.get_proc_address = getProc;
            hardware = request;
            return graphicsAsked = true;
        }
        case RETRO_ENVIRONMENT_SET_VARIABLES:
            for (auto entry = static_cast<retro_variable*>(data); entry && entry->key; ++entry) {
                std::string value = entry->value ? entry->value : "";
                const auto start = value.find("; ");
                if (start != std::string::npos) value.erase(0, start + 2);
                options.try_emplace(entry->key, value.substr(0, value.find('|')));
            }
            return true;
        case RETRO_ENVIRONMENT_SET_CORE_OPTIONS:
        case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_INTL: {
            auto entry = command == RETRO_ENVIRONMENT_SET_CORE_OPTIONS ? static_cast<const retro_core_option_definition*>(data)
                : static_cast<const retro_core_options_intl*>(data)->us;
            for (; entry && entry->key; ++entry)
                options.try_emplace(entry->key, entry->default_value ? entry->default_value : entry->values[0].value);
            return true;
        }
        case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_V2:
        case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_V2_INTL: {
            auto all = command == RETRO_ENVIRONMENT_SET_CORE_OPTIONS_V2 ? static_cast<const retro_core_options_v2*>(data)
                : static_cast<const retro_core_options_v2_intl*>(data)->us;
            for (auto entry = all ? all->definitions : nullptr; entry && entry->key; ++entry)
                options.try_emplace(entry->key, entry->default_value ? entry->default_value : entry->values[0].value);
            return true;
        }
        case RETRO_ENVIRONMENT_GET_VARIABLE: {
            auto* variable = static_cast<retro_variable*>(data);
            if (!variable || !variable->key) return false;
            const auto found = options.find(variable->key);
            variable->value = found == options.end() ? nullptr : found->second.c_str();
            return variable->value != nullptr;
        }
        case RETRO_ENVIRONMENT_SET_MESSAGE:
            note("Message: %s", static_cast<const retro_message*>(data)->msg); return true;
        case RETRO_ENVIRONMENT_SHUTDOWN: shutdownAsked = true; return true;
        case RETRO_ENVIRONMENT_SET_INPUT_DESCRIPTORS:
        case RETRO_ENVIRONMENT_SET_CONTROLLER_INFO:
        case RETRO_ENVIRONMENT_SET_PERFORMANCE_LEVEL: return true;
        default: return false;
    }
}

int16_t input(unsigned port, unsigned device, unsigned index, unsigned id) {
    if (port) return 0;
    switch (device & RETRO_DEVICE_MASK) {
        case RETRO_DEVICE_JOYPAD:
            if (id == RETRO_DEVICE_ID_JOYPAD_MASK) return static_cast<int16_t>(buttons.load());
            return id < 16 && (buttons & (1 << id));
        case RETRO_DEVICE_ANALOG:
            if (index != RETRO_DEVICE_INDEX_ANALOG_LEFT) return 0;
            return static_cast<int16_t>(id == RETRO_DEVICE_ID_ANALOG_X ? stickX.load() : stickY.load());
        case RETRO_DEVICE_POINTER:
            if (index) return 0;
            if (id == RETRO_DEVICE_ID_POINTER_PRESSED || id == RETRO_DEVICE_ID_POINTER_COUNT) return touching;
            return static_cast<int16_t>(id == RETRO_DEVICE_ID_POINTER_X ? touchX.load()
                : id == RETRO_DEVICE_ID_POINTER_Y ? touchY.load() : 0);
        default: return 0;
    }
}

void video(const void* data, unsigned w, unsigned h, size_t) {
    if (data != RETRO_HW_FRAME_BUFFER_VALID || !w || !h) return;
    if (w != frame[0] || h != frame[1]) note("Picture is %ux%u", w, h);
    frame[0] = w;
    frame[1] = h;
    aspect = static_cast<float>(w) / h;
}

size_t sound(const int16_t* data, size_t frames) {
    audioFrames += static_cast<long>(frames);
    if (!audio && av.timing.sample_rate > 0) {
        AAudioStreamBuilder* builder;
        if (AAudio_createStreamBuilder(&builder) == AAUDIO_OK) {
            AAudioStreamBuilder_setFormat(builder, AAUDIO_FORMAT_PCM_I16);
            AAudioStreamBuilder_setChannelCount(builder, 2);
            AAudioStreamBuilder_setSampleRate(builder, static_cast<int32_t>(av.timing.sample_rate));
            AAudioStreamBuilder_setBufferCapacityInFrames(builder, 8192);
            if (AAudioStreamBuilder_openStream(builder, &audio) == AAUDIO_OK) {
                AAudioStream_setBufferSizeInFrames(audio, 4096);
                AAudioStream_requestStart(audio);
            } else audio = nullptr;
            AAudioStreamBuilder_delete(builder);
        }
    }
    if (audio && !unlimited && !muted &&
        AAudioStream_write(audio, data, static_cast<int32_t>(frames), 0) == AAUDIO_ERROR_DISCONNECTED) {
        AAudioStream_close(audio); // Headphones came or went. The next sound opens the new output.
        audio = nullptr;
    }
    return frames;
}
void soundOne(int16_t left, int16_t right) { const int16_t both[] = {left, right}; sound(both, 1); }

/** Copies the core's picture to the window, leaving the core's own OpenGL settings as they were. */
void present() {
    if (screen == EGL_NO_SURFACE || !frame[0]) return;
    EGLint w = 0, h = 0;
    eglQuerySurface(display, screen, EGL_WIDTH, &w);
    eglQuerySurface(display, screen, EGL_HEIGHT, &h);
    GLint read, draw;
    GLfloat color[4];
    GLboolean mask[4];
    glGetIntegerv(GL_READ_FRAMEBUFFER_BINDING, &read);
    glGetIntegerv(GL_DRAW_FRAMEBUFFER_BINDING, &draw);
    glGetFloatv(GL_COLOR_CLEAR_VALUE, color);
    glGetBooleanv(GL_COLOR_WRITEMASK, mask);
    const auto scissor = glIsEnabled(GL_SCISSOR_TEST);
    glBindFramebuffer(GL_READ_FRAMEBUFFER, framebuffer);
    glBindFramebuffer(GL_DRAW_FRAMEBUFFER, 0);
    glDisable(GL_SCISSOR_TEST);
    glColorMask(GL_TRUE, GL_TRUE, GL_TRUE, GL_TRUE);
    glClearColor(0, 0, 0, 1);
    glClear(GL_COLOR_BUFFER_BIT);
    const GLint low = hardware.bottom_left_origin ? 0 : static_cast<GLint>(frame[1]), high = static_cast<GLint>(frame[1]) - low;
    glBlitFramebuffer(0, low, static_cast<GLint>(frame[0]), high, rect[0], h - rect[3], rect[2], h - rect[1],
                      GL_COLOR_BUFFER_BIT, GL_LINEAR);
    glBindFramebuffer(GL_READ_FRAMEBUFFER, read);
    glBindFramebuffer(GL_DRAW_FRAMEBUFFER, draw);
    glColorMask(mask[0], mask[1], mask[2], mask[3]);
    glClearColor(color[0], color[1], color[2], color[3]);
    if (scissor) glEnable(GL_SCISSOR_TEST);
    eglSwapBuffers(display, screen);
}

/** Waits while there is nothing to draw on. Returns false when the game should close. */
bool followWindow() {
    std::unique_lock<std::mutex> guard(lock);
    while (true) {
        if (windowNew) {
            windowNew = false;
            eglMakeCurrent(display, offscreen, offscreen, context);
            if (screen != EGL_NO_SURFACE) eglDestroySurface(display, screen);
            screen = window ? eglCreateWindowSurface(display, config, window, nullptr) : EGL_NO_SURFACE;
            if (screen != EGL_NO_SURFACE) {
                eglMakeCurrent(display, screen, screen, context);
                eglSwapInterval(display, 0);
            }
            windowBusy = screen != EGL_NO_SURFACE;
            changed.notify_all();
        }
        if (quit) return false;
        if (screen != EGL_NO_SURFACE && !paused) return true;
        if (audio) AAudioStream_requestPause(audio);
        changed.wait(guard);
        if (audio) AAudioStream_requestStart(audio);
    }
}

void run() {
    void* library = nullptr;
    bool initialized = false, loaded = false;
#define FUNCTIONS(X) X(retro_set_environment) X(retro_set_video_refresh) X(retro_set_audio_sample) \
    X(retro_set_audio_sample_batch) X(retro_set_input_poll) X(retro_set_input_state) X(retro_init) X(retro_deinit) \
    X(retro_get_system_info) X(retro_get_system_av_info) X(retro_load_game) X(retro_unload_game) X(retro_run) \
    X(retro_set_controller_port_device)
#define DECLARE(name) decltype(&::name) name = nullptr;
    FUNCTIONS(DECLARE)
    try {
        openGraphics();
        library = dlopen(corePath.c_str(), RTLD_NOW | RTLD_LOCAL);
        if (!library) throw std::runtime_error(dlerror());
#define RESOLVE(name) name = reinterpret_cast<decltype(name)>(dlsym(library, #name)); \
        if (!name) throw std::runtime_error("The core is missing " #name);
        FUNCTIONS(RESOLVE)
        options["citra_graphics_api"] = "OpenGL"; // This app only draws with OpenGL; "auto" picks Vulkan.
        if (compatible) options["citra_use_hw_shader"] = "disabled"; // Avoids geometry shaders.
        retro_set_environment(environment);
        retro_set_video_refresh(video);
        retro_set_audio_sample(soundOne);
        retro_set_audio_sample_batch(sound);
        retro_set_input_poll([] {});
        retro_set_input_state(input);
        retro_init();
        initialized = true;
        retro_system_info info{};
        retro_get_system_info(&info);
        note("Core: %s %s", info.library_name, info.library_version);
        for (const auto& [key, value] : options) note("  %s = %s", key.c_str(), value.c_str());
        const retro_game_info game{romPath.c_str(), nullptr, 0, nullptr};
        if (!retro_load_game(&game)) throw std::runtime_error("The 3DS core could not open this game. It may be encrypted or damaged.");
        loaded = true;
        retro_set_controller_port_device(0, RETRO_DEVICE_JOYPAD);
        retro_get_system_av_info(&av);
        note("Opened: %ux%u (up to %ux%u), %.2f fps, %.0f Hz", av.geometry.base_width, av.geometry.base_height,
             av.geometry.max_width, av.geometry.max_height, av.timing.fps, av.timing.sample_rate);
        if (!graphicsAsked) throw std::runtime_error("The 3DS core did not accept this phone's graphics.");
        makeFramebuffer();
        if (hardware.context_reset) hardware.context_reset();
        const double fps = av.timing.fps > 20 && av.timing.fps < 130 ? av.timing.fps : 60;
        const auto interval = std::chrono::duration_cast<Clock::duration>(std::chrono::duration<double>(1 / fps));
        ready = true;
        auto next = Clock::now(), since = next, shown = next;
        Clock::duration working{};
        int frames = 0, reports = 0;
        audioFrames = 0;
        while (followWindow() && !shutdownAsked) {
            const auto begin = Clock::now();
            if (begin - since > std::chrono::seconds(3)) { // Back from a pause.
                since = next = begin;
                working = {};
                frames = 0;
                audioFrames = 0;
            }
            retro_run();
            if (!unlimited || Clock::now() - shown > std::chrono::milliseconds(15)) {
                present();
                shown = Clock::now();
            }
            auto now = Clock::now();
            working += now - begin;
            ++frames;
            if (now - since >= std::chrono::seconds(1)) {
                const double seconds = std::chrono::duration<double>(now - since).count();
                speed = static_cast<float>(frames / seconds / fps * 100);
                busy = static_cast<float>(std::chrono::duration<double, std::milli>(working).count() / frames);
                if (++reports % 10 == 1) {
                    note("Speed %.0f%%, %.1f ms a frame, sound %.0f%%%s", speed.load(), busy.load(),
                         audioFrames / seconds / av.timing.sample_rate * 100, unlimited ? ", no limit" : "");
                }
                since = now;
                working = {};
                frames = 0;
                audioFrames = 0;
            }
            next += interval;
            if (unlimited || now - next > std::chrono::milliseconds(80)) next = now;
            else std::this_thread::sleep_until(next);
        }
        note("Closing normally");
    } catch (const std::exception& error) {
        note("Stopped: %s", error.what());
        std::lock_guard<std::mutex> guard(lock);
        failure = error.what();
    }
    if (hardware.context_destroy && ready) hardware.context_destroy(); // Before unloading: the core still needs its game here.
    if (loaded) retro_unload_game();
    if (initialized) retro_deinit();
    if (audio) AAudioStream_close(audio);
    audio = nullptr;
    if (display != EGL_NO_DISPLAY) eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
    if (screen != EGL_NO_SURFACE) eglDestroySurface(display, screen);
    screen = EGL_NO_SURFACE;
    note("Closed");
    std::lock_guard<std::mutex> guard(lock);
    windowBusy = false;
    ended = true;
    changed.notify_all();
}

/**
 * The core does not offer the console's memory to its host, so this finds where it may be: its 256 MB are one
 * block, far bigger than any other, so the few plain memory areas of at least that size are all there is to search.
 */
std::vector<std::pair<uintptr_t, uintptr_t>> bigAreas() {
    std::vector<std::pair<uintptr_t, uintptr_t>> areas;
    FILE* maps = fopen("/proc/self/maps", "r");
    if (!maps) return areas;
    char line[512];
    while (fgets(line, sizeof line, maps)) {
        unsigned long long from = 0, to = 0, inode = 1;
        char access[5] = "";
        if (sscanf(line, "%llx-%llx %4s %*x %*s %llu", &from, &to, access, &inode) != 4) continue;
        const auto size = to - from;
        if (inode || access[0] != 'r' || access[1] != 'w' || size < 0x10000000 || size > 0x30000000) continue;
        if (strstr(line, "dalvik")) continue;
        areas.emplace_back(from, to);
    }
    fclose(maps);
    return areas;
}

/** Copies memory through the system, which fails where a plain read would crash if the core has let it go. */
size_t peek(uintptr_t at, void* into, size_t size) {
    iovec here{into, size}, there{reinterpret_cast<void*>(at), size};
    const auto copied = process_vm_readv(getpid(), &here, 1, &there, 1, 0);
    return copied < 0 ? 0 : static_cast<size_t>(copied);
}

std::string text(JNIEnv* env, jstring value) {
    const char* chars = env->GetStringUTFChars(value, nullptr);
    std::string result(chars ? chars : "");
    if (chars) env->ReleaseStringUTFChars(value, chars);
    return result;
}
}

#define NATIVE(type, name) extern "C" JNIEXPORT type JNICALL Java_org_eos_threeds_ThreeDs_native##name

NATIVE(void, Open)(JNIEnv* env, jclass, jstring rom, jstring system, jstring save, jstring log,
                   jboolean compatibility) {
    if (worker.joinable()) return;
    compatible = compatibility;
    romPath = text(env, rom);
    systemDir = text(env, system);
    saveDir = text(env, save);
    logFile = fopen(text(env, log).c_str(), "a");
    worker = std::thread(run);
}
NATIVE(void, Surface)(JNIEnv* env, jclass, jobject surface) {
    std::unique_lock<std::mutex> guard(lock);
    auto* old = window;
    window = surface ? ANativeWindow_fromSurface(env, surface) : nullptr;
    windowNew = true;
    changed.notify_all();
    // Android takes the surface away once this returns, so let the drawing thread leave it first.
    if (!window) changed.wait_for(guard, std::chrono::seconds(2), [] { return !windowBusy || ended; });
    if (old) ANativeWindow_release(old);
}
NATIVE(void, Pause)(JNIEnv*, jclass, jboolean value) {
    std::lock_guard<std::mutex> guard(lock);
    paused = value;
    changed.notify_all();
}
NATIVE(void, Picture)(JNIEnv*, jclass, jint l, jint t, jint r, jint b) { rect[0] = l; rect[1] = t; rect[2] = r; rect[3] = b; }
NATIVE(void, Input)(JNIEnv*, jclass, jint held, jint x, jint y, jboolean touch, jint tx, jint ty) {
    buttons = held; stickX = x; stickY = y; touchX = tx; touchY = ty; touching = touch;
}
NATIVE(void, Unlimited)(JNIEnv*, jclass, jboolean value) { unlimited = value; }
NATIVE(void, Mute)(JNIEnv*, jclass, jboolean value) { muted = value; }
NATIVE(jfloatArray, Stats)(JNIEnv* env, jclass) {
    const jfloat values[] = {speed, busy, aspect, ready ? 1.f : 0.f, ended ? 1.f : 0.f};
    auto result = env->NewFloatArray(5);
    env->SetFloatArrayRegion(result, 0, 5, values);
    return result;
}
NATIVE(jstring, Failure)(JNIEnv* env, jclass) {
    std::lock_guard<std::mutex> guard(lock);
    return failure.empty() ? nullptr : env->NewStringUTF(failure.c_str());
}
/** Every place, four bytes apart, where one of these byte strings is, as pairs of its number and the address. None may start with four zeros. */
NATIVE(jlongArray, Find)(JNIEnv* env, jclass, jobjectArray wanted, jint most) {
    std::vector<std::vector<uint8_t>> keys(static_cast<size_t>(env->GetArrayLength(wanted)));
    std::vector<uint8_t> maybe(1 << 16);
    const auto slot = [](uint32_t word) { return word * 0x9E3779B1u >> 16; };
    size_t longest = 4;
    for (size_t i = 0; i < keys.size(); ++i) {
        auto bytes = static_cast<jbyteArray>(env->GetObjectArrayElement(wanted, static_cast<jsize>(i)));
        keys[i].resize(static_cast<size_t>(env->GetArrayLength(bytes)));
        env->GetByteArrayRegion(bytes, 0, static_cast<jsize>(keys[i].size()), reinterpret_cast<jbyte*>(keys[i].data()));
        env->DeleteLocalRef(bytes);
        if (keys[i].size() < 4) continue;
        uint32_t first;
        memcpy(&first, keys[i].data(), 4);
        maybe[slot(first)] = 1;
        longest = std::max(longest, keys[i].size());
    }
    std::vector<jlong> found;
    std::vector<int> counts(keys.size());
    constexpr size_t step = 1 << 22;
    std::vector<uint8_t> part(step + longest);
    for (const auto& [from, to] : bigAreas()) {
        for (auto at = from; at < to; at += step) {
            const auto size = peek(at, part.data(), std::min(part.size(), static_cast<size_t>(to - at)));
            const uint8_t* bytes = part.data();
            const uint8_t* hits = maybe.data();
            for (size_t i = 0, end = std::min(size & ~size_t{3}, step); i < end; i += 4) {
                uint32_t word;
                memcpy(&word, bytes + i, 4);
                if (!word || !hits[slot(word)]) continue;
                for (size_t k = 0; k < keys.size(); ++k) {
                    const auto& key = keys[k];
                    if (key.size() < 4 || i + key.size() > size || counts[k] >= most || memcmp(bytes + i, key.data(), key.size())) continue;
                    ++counts[k];
                    found.push_back(static_cast<jlong>(k));
                    found.push_back(static_cast<jlong>(at + i));
                }
            }
        }
    }
    auto result = env->NewLongArray(static_cast<jsize>(found.size()));
    env->SetLongArrayRegion(result, 0, static_cast<jsize>(found.size()), found.data());
    return result;
}
NATIVE(jbyteArray, Read)(JNIEnv* env, jclass, jlong at, jint size) {
    std::vector<uint8_t> bytes(static_cast<size_t>(std::max(0, size)));
    if (bytes.empty() || peek(static_cast<uintptr_t>(at), bytes.data(), bytes.size()) != bytes.size()) return nullptr;
    auto result = env->NewByteArray(size);
    env->SetByteArrayRegion(result, 0, size, reinterpret_cast<const jbyte*>(bytes.data()));
    return result;
}
NATIVE(void, Close)(JNIEnv*, jclass) {
    {
        std::lock_guard<std::mutex> guard(lock);
        quit = true;
        changed.notify_all();
    }
    if (worker.joinable()) worker.join();
}
