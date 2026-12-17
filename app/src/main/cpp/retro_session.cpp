#include <jni.h>
#include <EGL/egl.h>
#include <GLES3/gl3.h>
#include <android/log.h>
#include <dlfcn.h>
#include <algorithm>
#include <chrono>
#include <cstdarg>
#include <cstdint>
#include <cstring>
#include <fstream>
#include <map>
#include <stdexcept>
#include <string>
#include <thread>
#include <vector>
#include "libretro.h"

struct retro_microphone {
    unsigned rate = 0;
    bool active = false;
};

namespace {

struct Session;
// Libretro callbacks carry no user data. Java serializes all core calls on one worker.
Session* current = nullptr;
constexpr unsigned maxFrame = 2048;
constexpr size_t maxState = 128 * 1024 * 1024;

struct Session {
    void* library = nullptr;
    bool initialized = false;
    bool loaded = false;
    bool shutdown = false;
    bool frameReady = false;
    bool render = true;
    bool sound = true, microphoneEnabled = false, preferInterpreter = false;
    std::string systemDir, saveDir, corePath, romPath;
    std::map<std::string, std::string> options;
    // The core's address space, as it publishes it. Pointers stay valid while the game is loaded.
    std::vector<retro_memory_descriptor> memoryMap;
    std::vector<char> rom;
    std::vector<jint> pixels;
    std::vector<uint32_t> glPixels;
    std::vector<jshort> pcm;
    unsigned width = 0, height = 0;
    retro_system_av_info av{};
    retro_pixel_format format = RETRO_PIXEL_FORMAT_0RGB1555;
    unsigned buttons = 0;
    int16_t stickX = 0, stickY = 0, cX = 0, cY = 0, touchX = 0, touchY = 0;
    bool touching = false;
    retro_frame_time_callback frameTime{};
    retro_hw_render_callback hardware{};
    EGLDisplay display = EGL_NO_DISPLAY;
    EGLContext context = EGL_NO_CONTEXT;
    EGLSurface surface = EGL_NO_SURFACE;
    GLuint framebuffer = 0, color = 0, depth = 0;
    jmethodID videoMethod = nullptr, audioMethod = nullptr, microphoneMethod = nullptr;
    JavaVM* vm = nullptr;
    jobject bridge = nullptr;
    retro_microphone_t microphone{};
    jintArray javaPixels = nullptr;
    jshortArray javaAudio = nullptr;
    jsize audioCapacity = 0;
    // Link play: the core's packet interface, and packets it sent that Java has not yet taken.
    // Each is a big-endian 16-bit receiver and 32-bit length, then the data.
    retro_netpacket_callback netpacket{};
    bool hasNetpacket = false, linked = false;
    std::vector<uint8_t> outbox;
    // Set during step, so the core can read the network in the middle of a frame.
    JNIEnv* stepEnv = nullptr;
    jobject stepObject = nullptr;
    jmethodID linkPollMethod = nullptr;
    std::chrono::steady_clock::time_point lastPoll{};
    // While the game waits for a friend, inside one frame: see linkPoll.
    bool linkPacing = true;
    std::chrono::steady_clock::time_point stepStart{}, firstWaitPoll{};
    int waitPolls = 0;
    // Frames run while linked, and of those, frames in which the game waited for a friend.
    int linkFrames = 0, linkWaitFrames = 0;
    bool waitedThisFrame = false;

#define RETRO_FUNCTIONS(X) \
    X(retro_api_version) X(retro_init) X(retro_deinit) X(retro_get_system_info) \
    X(retro_get_system_av_info) X(retro_set_environment) X(retro_set_video_refresh) \
    X(retro_set_audio_sample) X(retro_set_audio_sample_batch) X(retro_set_input_poll) \
    X(retro_set_input_state) X(retro_set_controller_port_device) X(retro_load_game) \
    X(retro_unload_game) X(retro_run) X(retro_reset) X(retro_serialize_size) \
    X(retro_serialize) X(retro_unserialize) X(retro_get_memory_size) \
    X(retro_get_memory_data) X(retro_cheat_reset) X(retro_cheat_set)
#define DECLARE(name) decltype(&::name) name = nullptr;
    RETRO_FUNCTIONS(DECLARE)
#undef DECLARE

    void open();
    void close(JNIEnv* env);
    bool setupGraphics(retro_hw_render_callback& request);
    void video(const void* data, unsigned w, unsigned h, size_t pitch);
    void setOption(const char* key, const char* choices);
};

void logCore(enum retro_log_level level, const char* format, ...) {
    if (level == RETRO_LOG_DEBUG) return;
    va_list arguments;
    va_start(arguments, format);
    const auto priority = level == RETRO_LOG_ERROR ? ANDROID_LOG_ERROR
        : level == RETRO_LOG_WARN ? ANDROID_LOG_WARN : ANDROID_LOG_INFO;
    __android_log_vprint(priority, "DeltaCore", format, arguments);
    va_end(arguments);
}

uintptr_t getFramebuffer() { return current->framebuffer; }
retro_proc_address_t getProc(const char* name) {
    auto address = eglGetProcAddress(name);
    if (address) return address;
    return reinterpret_cast<retro_proc_address_t>(dlsym(RTLD_DEFAULT, name));
}

bool Session::setupGraphics(retro_hw_render_callback& request) {
    if (request.context_type != RETRO_HW_CONTEXT_OPENGLES2 &&
        request.context_type != RETRO_HW_CONTEXT_OPENGLES3 &&
        request.context_type != RETRO_HW_CONTEXT_OPENGLES_VERSION) return false;
    if (context == EGL_NO_CONTEXT) {
        const auto version = request.context_type == RETRO_HW_CONTEXT_OPENGLES2 ? 2 : 3;
        const EGLint configAttrs[] = {EGL_RENDERABLE_TYPE, version == 2 ? EGL_OPENGL_ES2_BIT : 0x0040,
            EGL_SURFACE_TYPE, EGL_PBUFFER_BIT, EGL_RED_SIZE, 8, EGL_GREEN_SIZE, 8,
            EGL_BLUE_SIZE, 8, EGL_ALPHA_SIZE, 8, EGL_NONE};
        const EGLint contextAttrs[] = {EGL_CONTEXT_CLIENT_VERSION, version, EGL_NONE};
        const EGLint surfaceAttrs[] = {EGL_WIDTH, 1, EGL_HEIGHT, 1, EGL_NONE};
        EGLConfig config;
        EGLint count = 0;
        display = eglGetDisplay(EGL_DEFAULT_DISPLAY);
        if (display == EGL_NO_DISPLAY || !eglInitialize(display, nullptr, nullptr) ||
            !eglBindAPI(EGL_OPENGL_ES_API) ||
            !eglChooseConfig(display, configAttrs, &config, 1, &count) || !count) return false;
        context = eglCreateContext(display, config, EGL_NO_CONTEXT, contextAttrs);
        surface = eglCreatePbufferSurface(display, config, surfaceAttrs);
        if (context == EGL_NO_CONTEXT || surface == EGL_NO_SURFACE ||
            !eglMakeCurrent(display, surface, surface, context)) return false;
        glGenTextures(1, &color);
        glBindTexture(GL_TEXTURE_2D, color);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_NEAREST);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_NEAREST);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA, maxFrame, maxFrame, 0, GL_RGBA, GL_UNSIGNED_BYTE, nullptr);
        glGenFramebuffers(1, &framebuffer);
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, color, 0);
        if (request.depth || request.stencil) {
            glGenRenderbuffers(1, &depth);
            glBindRenderbuffer(GL_RENDERBUFFER, depth);
            glRenderbufferStorage(GL_RENDERBUFFER, request.stencil ? GL_DEPTH24_STENCIL8 : GL_DEPTH_COMPONENT16,
                                   maxFrame, maxFrame);
            glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, depth);
            if (request.stencil) {
                glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_STENCIL_ATTACHMENT, GL_RENDERBUFFER, depth);
            }
        }
        if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) return false;
    }
    request.get_current_framebuffer = getFramebuffer;
    request.get_proc_address = getProc;
    hardware = request;
    return true;
}

void Session::setOption(const char* key, const char* choices) {
    if (key == nullptr || choices == nullptr) return;
    options.try_emplace(key, choices);
}

bool environment(unsigned command, void* data) {
    auto& session = *current;
    switch (command) {
        case RETRO_ENVIRONMENT_GET_CAN_DUPE:
        case RETRO_ENVIRONMENT_GET_INPUT_BITMASKS:
            if (data) *static_cast<bool*>(data) = true;
            return true;
        case RETRO_ENVIRONMENT_GET_VARIABLE_UPDATE:
            *static_cast<bool*>(data) = false;
            return true;
        case RETRO_ENVIRONMENT_GET_CORE_OPTIONS_VERSION:
            *static_cast<unsigned*>(data) = 2;
            return true;
        case RETRO_ENVIRONMENT_GET_INPUT_MAX_USERS:
            *static_cast<unsigned*>(data) = 1;
            return true;
        case RETRO_ENVIRONMENT_GET_LANGUAGE:
            *static_cast<unsigned*>(data) = RETRO_LANGUAGE_ENGLISH;
            return true;
        case RETRO_ENVIRONMENT_GET_SYSTEM_DIRECTORY:
        case RETRO_ENVIRONMENT_GET_CORE_ASSETS_DIRECTORY:
            *static_cast<const char**>(data) = session.systemDir.c_str();
            return true;
        case RETRO_ENVIRONMENT_GET_SAVE_DIRECTORY:
            *static_cast<const char**>(data) = session.saveDir.c_str();
            return true;
        case RETRO_ENVIRONMENT_GET_LIBRETRO_PATH:
            *static_cast<const char**>(data) = session.corePath.c_str();
            return true;
        case RETRO_ENVIRONMENT_GET_LOG_INTERFACE:
            static_cast<retro_log_callback*>(data)->log = logCore;
            return true;
        case RETRO_ENVIRONMENT_GET_MICROPHONE_INTERFACE: {
            auto* request = static_cast<retro_microphone_interface*>(data);
            if (!session.microphoneEnabled || !request ||
                request->interface_version != RETRO_MICROPHONE_INTERFACE_VERSION) return false;
            *request = {
                RETRO_MICROPHONE_INTERFACE_VERSION,
                [](const retro_microphone_params_t* params) -> retro_microphone_t* {
                    auto& mic = current->microphone;
                    if (mic.rate) return nullptr;
                    mic.rate = params && params->rate ? params->rate : 44100;
                    return &mic;
                },
                [](retro_microphone_t* mic) { if (mic) *mic = {}; },
                [](const retro_microphone_t* mic, retro_microphone_params_t* params) {
                    if (!mic || !params) return false;
                    params->rate = mic->rate;
                    return true;
                },
                [](retro_microphone_t* mic, bool active) {
                    if (!mic) return false;
                    mic->active = active;
                    return true;
                },
                [](const retro_microphone_t* mic) { return mic && mic->active; },
                [](retro_microphone_t* mic, int16_t* samples, size_t count) {
                    if (!mic || !mic->active || !samples || count > 16384) return 0;
                    auto& state = *current;
                    JNIEnv* env = nullptr;
                    if (state.vm->GetEnv(reinterpret_cast<void**>(&env), JNI_VERSION_1_6) != JNI_OK) return 0;
                    jobject buffer = env->NewDirectByteBuffer(samples, static_cast<jlong>(count * sizeof(int16_t)));
                    if (!buffer) return 0;
                    const auto read = env->CallIntMethod(state.bridge, state.microphoneMethod, buffer,
                                                         static_cast<jint>(count), static_cast<jint>(mic->rate));
                    env->DeleteLocalRef(buffer);
                    return static_cast<int>(read);
                },
            };
            return true;
        }
        case RETRO_ENVIRONMENT_GET_AUDIO_VIDEO_ENABLE:
            *static_cast<int*>(data) = (session.render ? 1 : 0) | (session.sound ? 2 : 0);
            return true;
        case RETRO_ENVIRONMENT_GET_PREFERRED_HW_RENDER:
            *static_cast<unsigned*>(data) = RETRO_HW_CONTEXT_OPENGLES3;
            return true;
        case RETRO_ENVIRONMENT_SET_PIXEL_FORMAT:
            session.format = *static_cast<retro_pixel_format*>(data);
            return session.format == RETRO_PIXEL_FORMAT_XRGB8888 ||
                session.format == RETRO_PIXEL_FORMAT_RGB565 || session.format == RETRO_PIXEL_FORMAT_0RGB1555;
        case RETRO_ENVIRONMENT_SET_GEOMETRY:
            session.av.geometry = *static_cast<retro_game_geometry*>(data);
            return true;
        case RETRO_ENVIRONMENT_SET_SYSTEM_AV_INFO:
            session.av = *static_cast<retro_system_av_info*>(data);
            return true;
        case RETRO_ENVIRONMENT_SET_FRAME_TIME_CALLBACK:
            session.frameTime = *static_cast<retro_frame_time_callback*>(data);
            return true;
        case RETRO_ENVIRONMENT_SET_HW_RENDER:
        case RETRO_ENVIRONMENT_SET_HW_RENDER | RETRO_ENVIRONMENT_EXPERIMENTAL:
            return data && session.setupGraphics(*static_cast<retro_hw_render_callback*>(data));
        case RETRO_ENVIRONMENT_SET_VARIABLES:
            for (auto entry = static_cast<retro_variable*>(data); entry && entry->key; ++entry) {
                std::string value = entry->value ? entry->value : "";
                const auto start = value.find("; ");
                if (start != std::string::npos) value.erase(0, start + 2);
                session.setOption(entry->key, value.substr(0, value.find('|')).c_str());
            }
            return true;
        case RETRO_ENVIRONMENT_SET_CORE_OPTIONS:
        case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_INTL: {
            const auto definitions = command == RETRO_ENVIRONMENT_SET_CORE_OPTIONS
                ? static_cast<const retro_core_option_definition*>(data)
                : (data ? static_cast<const retro_core_options_intl*>(data)->us : nullptr);
            for (auto entry = definitions; entry && entry->key; ++entry) {
                session.setOption(entry->key, entry->default_value ? entry->default_value : entry->values[0].value);
            }
            return true;
        }
        case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_V2:
        case RETRO_ENVIRONMENT_SET_CORE_OPTIONS_V2_INTL: {
            const auto options = command == RETRO_ENVIRONMENT_SET_CORE_OPTIONS_V2
                ? static_cast<const retro_core_options_v2*>(data)
                : (data ? static_cast<const retro_core_options_v2_intl*>(data)->us : nullptr);
            for (auto entry = options ? options->definitions : nullptr; entry && entry->key; ++entry) {
                session.setOption(entry->key, entry->default_value ? entry->default_value : entry->values[0].value);
            }
            // This frontend exposes values, but has no categorized core-options UI.
            return false;
        }
        case RETRO_ENVIRONMENT_GET_VARIABLE: {
            auto* variable = static_cast<retro_variable*>(data);
            if (!variable || !variable->key) return false;
            const auto found = session.options.find(variable->key);
            variable->value = found == session.options.end() ? nullptr : found->second.c_str();
            return true;
        }
        case RETRO_ENVIRONMENT_SHUTDOWN:
            session.shutdown = true;
            return true;
        case RETRO_ENVIRONMENT_SET_SUPPORT_NO_GAME:
        case RETRO_ENVIRONMENT_SET_INPUT_DESCRIPTORS:
        case RETRO_ENVIRONMENT_SET_CONTROLLER_INFO:
        case RETRO_ENVIRONMENT_SET_PERFORMANCE_LEVEL:
            return true;
        case RETRO_ENVIRONMENT_SET_NETPACKET_INTERFACE:
            if (!data) return false;
            session.netpacket = *static_cast<const retro_netpacket_callback*>(data);
            session.hasNetpacket = session.netpacket.start && session.netpacket.receive;
            return true;
        case RETRO_ENVIRONMENT_SET_MEMORY_MAPS: {
            const auto* map = static_cast<const retro_memory_map*>(data);
            session.memoryMap.clear();
            if (map && map->descriptors) {
                session.memoryMap.assign(map->descriptors, map->descriptors + map->num_descriptors);
            }
            return true;
        }
        default:
            return false;
    }
}

int16_t input(unsigned port, unsigned device, unsigned index, unsigned id) {
    const auto& session = *current;
    if (port != 0) return 0;
    switch (device & RETRO_DEVICE_MASK) {
        case RETRO_DEVICE_JOYPAD:
            if (id == RETRO_DEVICE_ID_JOYPAD_MASK) return static_cast<int16_t>(session.buttons);
            return id < 16 && (session.buttons & (1u << id));
        case RETRO_DEVICE_ANALOG:
            if (id > RETRO_DEVICE_ID_ANALOG_Y) return 0;
            if (index == RETRO_DEVICE_INDEX_ANALOG_LEFT) return id == 0 ? session.stickX : session.stickY;
            if (index == RETRO_DEVICE_INDEX_ANALOG_RIGHT) return id == 0 ? session.cX : session.cY;
            return 0;
        case RETRO_DEVICE_POINTER:
            if (index != 0) return 0;
            if (id == RETRO_DEVICE_ID_POINTER_COUNT || id == RETRO_DEVICE_ID_POINTER_PRESSED) {
                return session.touching;
            }
            if (id == RETRO_DEVICE_ID_POINTER_X) return session.touchX;
            if (id == RETRO_DEVICE_ID_POINTER_Y) return session.touchY;
            return 0;
        default:
            return 0;
    }
}

size_t audioBatch(const int16_t* data, size_t frames) {
    if (current->sound && frames <= 8192 && current->pcm.size() + frames * 2 <= 32768) {
        current->pcm.insert(current->pcm.end(), data, data + frames * 2);
    }
    return frames;
}

void audioSample(int16_t left, int16_t right) {
    const int16_t sample[] = {left, right};
    audioBatch(sample, 1);
}

void Session::video(const void* data, unsigned w, unsigned h, size_t pitch) {
    if (!render || !data || w == 0 || h == 0 || w > maxFrame || h > maxFrame) return;
    width = w;
    height = h;
    pixels.resize(w * h);
    if (data == RETRO_HW_FRAME_BUFFER_VALID) {
        glPixels.resize(w * h);
        GLint previous;
        glGetIntegerv(GL_FRAMEBUFFER_BINDING, &previous);
        glBindFramebuffer(GL_FRAMEBUFFER, framebuffer);
        glReadPixels(0, 0, w, h, GL_RGBA, GL_UNSIGNED_BYTE, glPixels.data());
        glBindFramebuffer(GL_FRAMEBUFFER, static_cast<GLuint>(previous));
        for (unsigned y = 0; y < h; ++y) {
            const auto* source = glPixels.data() + (hardware.bottom_left_origin ? h - 1 - y : y) * w;
            for (unsigned x = 0; x < w; ++x) {
                const auto rgba = source[x];
                pixels[y * w + x] = static_cast<jint>(0xff000000u | ((rgba & 0xff) << 16)
                    | (rgba & 0xff00) | ((rgba >> 16) & 0xff));
            }
        }
    } else {
        const auto bytes = format == RETRO_PIXEL_FORMAT_XRGB8888 ? 4u : 2u;
        if (pitch < w * bytes) return;
        for (unsigned y = 0; y < h; ++y) {
            auto* row = static_cast<const unsigned char*>(data) + y * pitch;
            for (unsigned x = 0; x < w; ++x) {
                uint32_t pixel = 0;
                std::memcpy(&pixel, row + x * bytes, bytes);
                if (bytes == 2) {
                    const bool rgb565 = format == RETRO_PIXEL_FORMAT_RGB565;
                    const auto red = (pixel >> (rgb565 ? 11 : 10)) & 31;
                    const auto green = (pixel >> 5) & (rgb565 ? 63 : 31);
                    const auto blue = pixel & 31;
                    pixel = ((red * 255 / 31) << 16) | ((green * 255 / (rgb565 ? 63 : 31)) << 8)
                        | (blue * 255 / 31);
                }
                pixels[y * w + x] = static_cast<jint>(0xff000000u | pixel);
            }
        }
    }
    frameReady = true;
}

// VBA-M switches the cartridge clock on only for game codes in its own list, so ROM hacks of the
// third-generation Pokemon games, including FireRed and LeafGreen hacks patched to use the clock,
// see a dead battery. Forcing it for every game would hide the ROM bytes that clock registers overlay.
bool wantsGbaClock(const std::string& path) {
    std::ifstream file(path, std::ios::binary);
    char code[4]{};
    if (!file.seekg(0xAC) || !file.read(code, sizeof code)) return false;
    const std::string family(code, 3);
    return family == "AXV" || family == "AXP" || family == "BPE" || family == "BPR" || family == "BPG";
}

void Session::open() {
    library = dlopen(corePath.c_str(), RTLD_NOW | RTLD_LOCAL);
    if (!library) throw std::runtime_error(dlerror());
#define RESOLVE(name) \
    name = reinterpret_cast<decltype(name)>(dlsym(library, #name)); \
    if (!name) throw std::runtime_error("Core is missing " #name);
    RETRO_FUNCTIONS(RESOLVE)
#undef RESOLVE
    if (retro_api_version() != RETRO_API_VERSION) throw std::runtime_error("Unsupported Libretro API version");
    if (corePath.find("melondsds") != std::string::npos) {
        options.emplace("melonds_touch_mode", "touch");
        options.emplace("melonds_render_mode", "software");
        options.emplace("melonds_screen_layout1", "top-bottom");
        options.emplace("melonds_mic_input", microphoneEnabled ? "microphone" : "blow");
        options.emplace("melonds_mic_input_active", "hold");
        options.emplace("melonds_homebrew_sdcard", "disabled");
        if (std::ifstream(systemDir + "/bios7.bin").good() && std::ifstream(systemDir + "/bios9.bin").good()) {
            options.emplace("melonds_sysfile_mode", "native");
        }
    } else if (corePath.find("gpsp") != std::string::npos) {
        // Only for link play. The game's clock follows the phone, as it does with VBA-M.
        options.emplace("gpsp_rtc_time_source", "system");
        if (wantsGbaClock(romPath)) options.emplace("gpsp_rtc", "enabled");
    } else if (corePath.find("vbam") != std::string::npos) {
        if (std::ifstream(systemDir + "/gba_bios.bin").good()) options.emplace("vbam_usebios", "enabled");
        if (wantsGbaClock(romPath)) options.emplace("vbam_forceRTCenable", "enabled");
    }
    if (preferInterpreter && corePath.find("mupen64plus") != std::string::npos) {
        options.emplace("mupen64plus-cpucore", "cached_interpreter");
    }
    retro_set_environment(environment);
    retro_set_video_refresh([](const void* data, unsigned w, unsigned h, size_t pitch) {
        current->video(data, w, h, pitch);
    });
    retro_set_audio_sample(audioSample);
    retro_set_audio_sample_batch(audioBatch);
    retro_set_input_poll([] {});
    retro_set_input_state(input);
    retro_init();
    initialized = true;
    retro_system_info info{};
    retro_get_system_info(&info);
    if (!info.need_fullpath) {
        std::ifstream file(romPath, std::ios::binary | std::ios::ate);
        const auto size = file.tellg();
        if (size <= 0 || size > 512 * 1024 * 1024) throw std::runtime_error("Could not read the game file");
        rom.resize(static_cast<size_t>(size));
        file.seekg(0);
        if (!file.read(rom.data(), size)) throw std::runtime_error("Could not read the game file");
    }
    retro_game_info game{romPath.c_str(), rom.empty() ? nullptr : rom.data(), rom.size(), nullptr};
    if (!retro_load_game(&game)) throw std::runtime_error("The core could not load this game. Check the ROM and required BIOS.");
    loaded = true;
    retro_set_controller_port_device(0, RETRO_DEVICE_JOYPAD);
    retro_get_system_av_info(&av);
    if (hardware.context_reset) hardware.context_reset();
}

void Session::close(JNIEnv* env) {
    if (linked && netpacket.stop) netpacket.stop();
    linked = false;
    if (loaded) retro_unload_game();
    if (hardware.context_destroy) hardware.context_destroy();
    if (initialized) retro_deinit();
    if (library) dlclose(library);
    if (display != EGL_NO_DISPLAY) {
        eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        if (surface != EGL_NO_SURFACE) eglDestroySurface(display, surface);
        if (context != EGL_NO_CONTEXT) eglDestroyContext(display, context);
        eglTerminate(display);
        eglReleaseThread();
    }
    if (javaPixels) env->DeleteGlobalRef(javaPixels);
    if (javaAudio) env->DeleteGlobalRef(javaAudio);
    if (bridge) env->DeleteGlobalRef(bridge);
}

std::string stringFromJava(JNIEnv* env, jstring value) {
    const auto* chars = env->GetStringUTFChars(value, nullptr);
    if (!chars) return {};
    std::string result(chars);
    env->ReleaseStringUTFChars(value, chars);
    return result;
}

void fail(JNIEnv* env, const char* message) {
    env->ThrowNew(env->FindClass("java/io/IOException"), message);
}

constexpr size_t maxOutbox = 4 * 1024 * 1024;

void linkSend(int, const void* buf, size_t len, uint16_t client_id) {
    auto& s = *current;
    if (!s.linked || !buf || !len || len > 64 * 1024) return;
    // A phone that stopped reading is dropped by Java long before this fills.
    if (s.outbox.size() + len + 6 > maxOutbox) return;
    const auto* bytes = static_cast<const uint8_t*>(buf);
    const uint8_t header[6] = {
        static_cast<uint8_t>(client_id >> 8), static_cast<uint8_t>(client_id),
        static_cast<uint8_t>(len >> 24), static_cast<uint8_t>(len >> 16),
        static_cast<uint8_t>(len >> 8), static_cast<uint8_t>(len)};
    s.outbox.insert(s.outbox.end(), header, header + sizeof header);
    s.outbox.insert(s.outbox.end(), bytes, bytes + len);
}

// The GBA wireless adapter waits for answers inside a frame and asks for news every 4096 emulated
// cycles, about a quarter of an emulated millisecond. A phone emulates a whole frame in a few real
// milliseconds and then idles until the next, so an answer that comes a moment later was only seen
// a frame later, and every exchange of a battle cost whole frames. At normal speed the wait now runs
// at the pace of real time for most of the frame, so such an answer ends it within the same frame.
// Past that, and in fast forward, Java's network is read at most once a real millisecond.
constexpr auto waitPollStep = std::chrono::microseconds(244);
constexpr auto pacedPartOfFrame = std::chrono::milliseconds(9);

void linkPoll() {
    auto& s = *current;
    if (!s.linked || !s.stepEnv || !s.linkPollMethod) return;
    s.waitedThisFrame = true;
    auto now = std::chrono::steady_clock::now();
    const auto pacedUntil = s.stepStart + pacedPartOfFrame;
    if (s.linkPacing && now < pacedUntil) {
        if (s.waitPolls == 0) s.firstWaitPoll = now;
        const auto target = std::min(s.firstWaitPoll + waitPollStep * s.waitPolls, pacedUntil);
        ++s.waitPolls;
        if (target > now) {
            std::this_thread::sleep_until(target);
            now = std::chrono::steady_clock::now();
        }
    } else if (now - s.lastPoll < std::chrono::milliseconds(1)) {
        return;
    }
    s.lastPoll = now;
    s.stepEnv->CallVoidMethod(s.stepObject, s.linkPollMethod);
    if (s.stepEnv->ExceptionCheck()) s.stepEnv->ExceptionClear();
}

jbyteArray copyBytes(JNIEnv* env, const void* data, size_t size) {
    if (!data || size == 0 || size > maxState) return nullptr;
    auto result = env->NewByteArray(static_cast<jsize>(size));
    if (result) {
        env->SetByteArrayRegion(result, 0, static_cast<jsize>(size), static_cast<const jbyte*>(data));
    }
    return result;
}
}

#define JNI_SESSION(name) Java_org_delta_android_EmulatorSession_##name

extern "C" JNIEXPORT void JNICALL JNI_SESSION(openCore)(
    JNIEnv* env, jobject object, jstring core, jstring rom, jstring system, jstring save, jboolean microphone,
    jboolean preferInterpreter
) {
    if (current) {
        fail(env, "An emulation session is already open");
        return;
    }
    current = new Session;
    try {
        current->corePath = stringFromJava(env, core);
        current->romPath = stringFromJava(env, rom);
        current->systemDir = stringFromJava(env, system);
        current->saveDir = stringFromJava(env, save);
        current->microphoneEnabled = microphone;
        current->preferInterpreter = preferInterpreter;
        const auto type = env->GetObjectClass(object);
        current->videoMethod = env->GetMethodID(type, "acceptVideo", "([IIIF)V");
        current->audioMethod = env->GetMethodID(type, "acceptAudio", "([SII)V");
        current->linkPollMethod = env->GetMethodID(type, "linkPoll", "()V");
        if (microphone) {
            env->GetJavaVM(&current->vm);
            current->bridge = env->NewGlobalRef(object);
            current->microphoneMethod = env->GetMethodID(type, "readMicrophone", "(Ljava/nio/ByteBuffer;II)I");
        }
        current->open();
    } catch (const std::exception& e) {
        const std::string message = e.what();
        current->close(env);
        delete current;
        current = nullptr;
        fail(env, message.c_str());
    }
}

extern "C" JNIEXPORT void JNICALL JNI_SESSION(closeCore)(JNIEnv* env, jobject) {
    if (current) {
        current->close(env);
        delete current;
        current = nullptr;
    }
}

extern "C" JNIEXPORT jdouble JNICALL JNI_SESSION(frameRate)(JNIEnv*, jobject) {
    return current->av.timing.fps;
}

extern "C" JNIEXPORT jboolean JNICALL JNI_SESSION(step)(
    JNIEnv* env, jobject object, jint buttons, jint x, jint y, jint cx, jint cy,
    jint touchX, jint touchY, jboolean touching, jboolean sound, jboolean render
) {
    auto& s = *current;
    s.buttons = buttons;
    s.stickX = x;
    s.stickY = y;
    s.cX = cx;
    s.cY = cy;
    s.touchX = touchX;
    s.touchY = touchY;
    s.touching = touching;
    s.sound = sound;
    s.render = render;
    s.frameReady = false;
    s.pcm.clear();
    if (s.frameTime.callback) s.frameTime.callback(s.frameTime.reference);
    s.stepEnv = env;
    s.stepObject = object;
    s.stepStart = std::chrono::steady_clock::now();
    s.waitPolls = 0;
    s.waitedThisFrame = false;
    if (s.linked && s.netpacket.poll) s.netpacket.poll();
    s.retro_run();
    if (s.linked) {
        ++s.linkFrames;
        if (s.waitedThisFrame) ++s.linkWaitFrames;
    }
    s.stepEnv = nullptr;
    s.stepObject = nullptr;
    if (env->ExceptionCheck()) return false;
    if (s.frameReady) {
        const auto size = static_cast<jsize>(s.pixels.size());
        if (!s.javaPixels || env->GetArrayLength(s.javaPixels) < size) {
            if (s.javaPixels) env->DeleteGlobalRef(s.javaPixels);
            const auto array = env->NewIntArray(size);
            s.javaPixels = array ? static_cast<jintArray>(env->NewGlobalRef(array)) : nullptr;
            if (array) env->DeleteLocalRef(array);
        }
        if (!s.javaPixels) return false;
        env->SetIntArrayRegion(s.javaPixels, 0, size, s.pixels.data());
        const float aspect = s.av.geometry.aspect_ratio;
        env->CallVoidMethod(object, s.videoMethod, s.javaPixels, s.width, s.height,
                             aspect > 0 ? aspect : static_cast<float>(s.width) / s.height);
        if (env->ExceptionCheck()) return false;
    }
    if (!s.pcm.empty()) {
        const auto count = static_cast<jsize>(s.pcm.size());
        if (s.audioCapacity < count) {
            if (s.javaAudio) env->DeleteGlobalRef(s.javaAudio);
            const auto array = env->NewShortArray(count);
            s.javaAudio = array ? static_cast<jshortArray>(env->NewGlobalRef(array)) : nullptr;
            s.audioCapacity = s.javaAudio ? count : 0;
            if (array) env->DeleteLocalRef(array);
        }
        if (!s.javaAudio) return false;
        env->SetShortArrayRegion(s.javaAudio, 0, count, s.pcm.data());
        env->CallVoidMethod(object, s.audioMethod, s.javaAudio, count, static_cast<jint>(s.av.timing.sample_rate));
    }
    return !s.shutdown;
}

extern "C" JNIEXPORT jbyteArray JNICALL JNI_SESSION(readSave)(JNIEnv* env, jobject, jboolean state) {
    auto& s = *current;
    if (!state) {
        return copyBytes(env, s.retro_get_memory_data(RETRO_MEMORY_SAVE_RAM),
                         s.retro_get_memory_size(RETRO_MEMORY_SAVE_RAM));
    }
    const auto size = s.retro_serialize_size();
    if (!size || size > maxState) return nullptr;
    std::vector<char> data(size);
    return s.retro_serialize(data.data(), data.size()) ? copyBytes(env, data.data(), data.size()) : nullptr;
}

extern "C" JNIEXPORT jboolean JNICALL JNI_SESSION(writeSave)(
    JNIEnv* env, jobject, jbyteArray input, jboolean state
) {
    auto& s = *current;
    const auto size = env->GetArrayLength(input);
    if (!size || static_cast<size_t>(size) > maxState) return false;
    if (state) {
        auto* data = env->GetByteArrayElements(input, nullptr);
        if (!data) return false;
        const bool success = s.retro_unserialize(data, static_cast<size_t>(size));
        env->ReleaseByteArrayElements(input, data, JNI_ABORT);
        return success;
    }
    auto* ram = s.retro_get_memory_data(RETRO_MEMORY_SAVE_RAM);
    const auto ramSize = s.retro_get_memory_size(RETRO_MEMORY_SAVE_RAM);
    // Other emulators append the cartridge clock to the save: VBA and mGBA add 44 or 48 bytes to Game
    // Boy saves, and mGBA (also PokeDaisy) a 16-byte footer to GBA saves. Gambatte keeps the Game Boy
    // clock apart and the GBA clock follows the phone, so the save RAM alone is taken.
    const bool clockAppended = static_cast<size_t>(size) > ramSize && static_cast<size_t>(size) - ramSize <= 48;
    if (!ram || !ramSize || (ramSize != static_cast<size_t>(size) && !clockAppended)) return false;
    env->GetByteArrayRegion(input, 0, static_cast<jsize>(ramSize), static_cast<jbyte*>(ram));
    return true;
}

// The cartridge clock, for cores that keep it apart from save RAM (Gambatte: Game Boy Color MBC3).
extern "C" JNIEXPORT jbyteArray JNICALL JNI_SESSION(readClock)(JNIEnv* env, jobject) {
    auto& s = *current;
    return copyBytes(env, s.retro_get_memory_data(RETRO_MEMORY_RTC), s.retro_get_memory_size(RETRO_MEMORY_RTC));
}

extern "C" JNIEXPORT jboolean JNICALL JNI_SESSION(writeClock)(JNIEnv* env, jobject, jbyteArray input) {
    auto& s = *current;
    auto* clock = s.retro_get_memory_data(RETRO_MEMORY_RTC);
    const auto size = env->GetArrayLength(input);
    if (!clock || s.retro_get_memory_size(RETRO_MEMORY_RTC) != static_cast<size_t>(size)) return false;
    env->GetByteArrayRegion(input, 0, size, static_cast<jbyte*>(clock));
    return true;
}

// Reads the emulated address space through the core's published memory map. Only plain ranges are
// followed (a read inside one descriptor's start..start+len); mirrors and disconnected bits are not,
// because readers ask for canonical addresses such as GBA work RAM at 0x02000000.
extern "C" JNIEXPORT jbyteArray JNICALL JNI_SESSION(readMemory)(JNIEnv* env, jobject, jlong address, jint size) {
    auto& s = *current;
    if (size <= 0 || size > 1024 * 1024 || address < 0) return nullptr;
    const auto start = static_cast<uint64_t>(address), count = static_cast<uint64_t>(size);
    for (const auto& region : s.memoryMap) {
        if (!region.ptr || start < region.start || start - region.start + count > region.len) continue;
        const auto* bytes = static_cast<const uint8_t*>(region.ptr) + region.offset + (start - region.start);
        return copyBytes(env, bytes, static_cast<size_t>(count));
    }
    return nullptr;
}

extern "C" JNIEXPORT void JNICALL JNI_SESSION(resetCore)(JNIEnv*, jobject) {
    current->retro_reset();
}

extern "C" JNIEXPORT void JNICALL JNI_SESSION(setCheats)(JNIEnv* env, jobject, jobjectArray codes) {
    current->retro_cheat_reset();
    for (jsize index = 0; index < env->GetArrayLength(codes); ++index) {
        auto code = static_cast<jstring>(env->GetObjectArrayElement(codes, index));
        const auto text = stringFromJava(env, code);
        current->retro_cheat_set(index, true, text.c_str());
        env->DeleteLocalRef(code);
    }
}

// Link play, all on the emulator worker. The host is player 0 and its friends 1 to 3.
extern "C" JNIEXPORT jboolean JNICALL JNI_SESSION(linkReady)(JNIEnv*, jobject) {
    return current && current->hasNetpacket;
}

// Phones link only when their cores speak the same protocol.
extern "C" JNIEXPORT jstring JNICALL JNI_SESSION(linkProtocol)(JNIEnv* env, jobject) {
    if (!current || !current->hasNetpacket) return nullptr;
    return env->NewStringUTF(current->netpacket.protocol_version ? current->netpacket.protocol_version : "unnamed");
}

extern "C" JNIEXPORT jobjectArray JNICALL JNI_SESSION(linkCoreInfo)(JNIEnv* env, jobject) {
    if (!current || !current->initialized) return nullptr;
    retro_system_info info{};
    current->retro_get_system_info(&info);
    auto result = env->NewObjectArray(2, env->FindClass("java/lang/String"), nullptr);
    if (!result) return nullptr;
    env->SetObjectArrayElement(result, 0, env->NewStringUTF(info.library_name ? info.library_name : ""));
    env->SetObjectArrayElement(result, 1, env->NewStringUTF(info.library_version ? info.library_version : ""));
    return result;
}

extern "C" JNIEXPORT void JNICALL JNI_SESSION(linkStart)(JNIEnv*, jobject, jint player) {
    auto& s = *current;
    if (!s.hasNetpacket || s.linked) return;
    s.outbox.clear();
    s.linked = true;
    s.netpacket.start(static_cast<uint16_t>(player), linkSend, linkPoll);
}

extern "C" JNIEXPORT jboolean JNICALL JNI_SESSION(linkJoined)(JNIEnv*, jobject, jint player) {
    auto& s = *current;
    if (!s.linked) return false;
    return !s.netpacket.connected || s.netpacket.connected(static_cast<uint16_t>(player));
}

extern "C" JNIEXPORT void JNICALL JNI_SESSION(linkLeft)(JNIEnv*, jobject, jint player) {
    auto& s = *current;
    if (s.linked && s.netpacket.disconnected) s.netpacket.disconnected(static_cast<uint16_t>(player));
}

// How many frames ran while linked, and how many of them waited for a friend, since last asked.
extern "C" JNIEXPORT jintArray JNICALL JNI_SESSION(linkWaits)(JNIEnv* env, jobject) {
    if (!current) return nullptr;
    const jint counts[2] = {current->linkFrames, current->linkWaitFrames};
    current->linkFrames = current->linkWaitFrames = 0;
    auto result = env->NewIntArray(2);
    if (result) env->SetIntArrayRegion(result, 0, 2, counts);
    return result;
}

// Off in fast forward, where the game should not wait for real time.
extern "C" JNIEXPORT void JNICALL JNI_SESSION(linkPace)(JNIEnv*, jobject, jboolean on) {
    if (current) current->linkPacing = on;
}

extern "C" JNIEXPORT void JNICALL JNI_SESSION(linkStop)(JNIEnv*, jobject) {
    auto& s = *current;
    if (!s.linked) return;
    s.linked = false;
    s.outbox.clear();
    if (s.netpacket.stop) s.netpacket.stop();
}

extern "C" JNIEXPORT void JNICALL JNI_SESSION(linkReceive)(JNIEnv* env, jobject, jbyteArray data, jint player) {
    auto& s = *current;
    const auto size = env->GetArrayLength(data);
    if (!s.linked || size <= 0) return;
    std::vector<uint8_t> bytes(static_cast<size_t>(size));
    env->GetByteArrayRegion(data, 0, size, reinterpret_cast<jbyte*>(bytes.data()));
    s.netpacket.receive(bytes.data(), bytes.size(), static_cast<uint16_t>(player));
}

extern "C" JNIEXPORT jbyteArray JNICALL JNI_SESSION(linkTake)(JNIEnv* env, jobject) {
    auto& s = *current;
    if (s.outbox.empty()) return nullptr;
    auto result = env->NewByteArray(static_cast<jsize>(s.outbox.size()));
    if (result) env->SetByteArrayRegion(result, 0, static_cast<jsize>(s.outbox.size()),
                                        reinterpret_cast<const jbyte*>(s.outbox.data()));
    s.outbox.clear();
    return result;
}
