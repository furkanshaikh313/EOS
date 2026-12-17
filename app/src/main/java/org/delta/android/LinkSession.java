package org.delta.android;

import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.InterfaceAddress;
import java.net.NetworkInterface;
import java.net.SocketTimeoutException;
import java.net.StandardSocketOptions;
import java.nio.ByteBuffer;
import java.nio.channels.ServerSocketChannel;
import java.nio.channels.SocketChannel;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Consumer;

/**
 * Link play between phones on the same Wi-Fi or hotspot. One phone hosts and up to three join it;
 * the host passes on what its friends send to each other. Each phone runs its own game, and the core
 * says what to send: for third-generation Pokemon games, gpSP fakes the link cable or wireless adapter
 * and copes with network delay itself.
 *
 * <p>The phones speak RetroArch's netplay protocol, in the mode RetroArch uses for cores with the
 * libretro packet interface, so EOS links with RetroArch running gpSP too, on iPhone, Android or a
 * computer, as host or as friend. Hosts are found the way RetroArch finds them on a LAN. The protocol
 * is in RetroArch's network/netplay: commands are a 32-bit id and payload size, big-endian, then the
 * payload; a packet for the core also carries a 32-bit player number before its data.
 *
 * <p>Everything but the finder and the host's answerer runs on the emulator worker, between frames or
 * while the core waits inside one.
 */
final class LinkSession {
    static final int PORT = 55435, DISCOVERY_PORT = 55435;
    static final int MAX_PLAYERS = 4;
    private static final int BROADCAST = 0xFFFF;

    private static final int MAGIC = 0x52414E50, FULL = 0x46554C4C, POKE = 0x504F4B45, DENIED = 0x44454E59;
    private static final int QUERY = 0x52414E51, ANSWER = 0x52414E53;
    private static final int LOW_PROTOCOL = 5, HIGH_PROTOCOL = 8;
    /** Endianness and the sizes of size_t and long, which only some cores care about: 64-bit Android. */
    private static final int PLATFORM = (8 << 15) | 8;

    private static final int NAK = 0x0001, DISCONNECT = 0x0002, NICK = 0x0020, INFO = 0x0022, SYNC = 0x0023,
            SPECTATE = 0x0024, PLAY = 0x0025, MODE = 0x0026, MODE_REFUSED = 0x0027, NETPACKET = 0x0048,
            PING_REQUEST = 0x1100, PING_RESPONSE = 0x1101, ALLOW_PAUSING = 0x2000, LATENCY_FRAMES = 0x2001;
    private static final int MODE_YOU = 1 << 31, MODE_PLAYING = 1 << 30;
    private static final int NAME = 32, DEVICES = 16, JOYPAD = 1;
    private static final int SYNC_SIZE = 8 + DEVICES * 4 + DEVICES + DEVICES * 4 + NAME;
    private static final int MODE_SIZE = 12 + DEVICES + NAME;
    private static final int AD_SIZE = 16 + 5 * 32 + 2 * 256;
    private static final int MAX_DATA = 64 * 1024, MAX_COMMAND = 4 << 20;
    /** A friend whose phone stops reading is dropped once this much waits for it. */
    private static final int MAX_QUEUED = 1 << 20;
    private static final long CONNECT_MILLIS = 12000, RETRY_MILLIS = 2000;

    private static final int WAIT_HEADER = 0, WAIT_NICK = 1, WAIT_INFO = 2, WAIT_SYNC = 3, READY = 4;

    /** The core's side, on the emulator worker. */
    interface Core {
        void start(int player);
        boolean joined(int player);
        void left(int player);
        void stop();
        void receive(byte[] data, int player);
        /** What the core sent since the last call: 16-bit receiver, 32-bit length, data; or null. */
        byte[] take();
    }

    /** News for the player. [ended] means the link is gone and the session should be closed. */
    interface Listener { void event(String message, boolean ended); }

    /**
     * What this phone tells the others: the core's name, its version, the packet protocol it speaks
     * (which must match), the game file's CRC-32, the game's name and this player's nickname.
     */
    record Game(String core, String coreVersion, String protocol, int crc, String content, String nick) {}

    private static final class Peer {
        final SocketChannel channel;
        ByteBuffer in = ByteBuffer.allocate(4096);
        final ArrayDeque<ByteBuffer> out = new ArrayDeque<>();
        int queued, player = -1, stage = WAIT_HEADER, protocol;
        boolean closing, playing;
        String nick = "";
        // Round trips to this peer, for the log: when the last ping went out, and the times since logged.
        long pingSent, pingTotal, pingWorst;
        int pings;
        Peer(SocketChannel channel) { this.channel = channel; }
    }

    /** Why a host cannot be joined, in words for the player. */
    private static final class Refused extends IOException {
        Refused(String message) { super(message); }
    }

    private final boolean hosting;
    private final Game game;
    private final Listener listener;
    private ServerSocketChannel server;
    /** Host: friends by player number (1 to 3), once they have a number. Client: the host at 0. */
    private final Peer[] peers = new Peer[MAX_PLAYERS];
    private final List<Peer> waiting = new ArrayList<>();
    private Peer connecting;
    private long deadline;
    private int player = -1, frame, attempts = 1;
    private InetSocketAddress hostAddress;
    private long attempt;
    private boolean started, ended;
    private Thread answerer;
    private DatagramSocket answerSocket;
    private final List<Runnable> onClose = new ArrayList<>();
    private long lastPing;
    private boolean inside;

    private LinkSession(boolean hosting, Game game, Listener listener) {
        this.hosting = hosting;
        this.game = game;
        this.listener = listener;
    }

    /** Starts hosting. Friends find it from EOS or from RetroArch's list of hosts on the network. */
    static LinkSession host(Game game, Listener listener) throws IOException {
        LinkSession link = new LinkSession(true, game, listener);
        link.server = ServerSocketChannel.open();
        try {
            link.server.bind(new InetSocketAddress(PORT));
        } catch (IOException taken) {
            link.server.bind(new InetSocketAddress(0));
        }
        link.server.configureBlocking(false);
        link.startAnswering();
        return link;
    }

    /** Joins the EOS or RetroArch host at [host]. */
    static LinkSession join(InetSocketAddress host, Game game, Listener listener) throws IOException {
        LinkSession link = new LinkSession(false, game, listener);
        link.hostAddress = host;
        link.deadline = System.currentTimeMillis() + CONNECT_MILLIS;
        link.connecting = new Peer(dial(host));
        link.attempt = System.currentTimeMillis();
        return link;
    }

    private static SocketChannel dial(InetSocketAddress host) throws IOException {
        SocketChannel channel = SocketChannel.open();
        channel.configureBlocking(false);
        channel.setOption(StandardSocketOptions.TCP_NODELAY, true);
        channel.connect(host);
        return channel;
    }

    /** Runs [action] once when the link closes, such as letting go of the Wi-Fi multicast lock. */
    void onClose(Runnable action) { onClose.add(action); }

    boolean hosting() { return hosting; }
    int port() { return server == null ? 0 : server.socket().getLocalPort(); }

    /** Everyone in the link, this phone included; 0 before a client is let in. */
    int players() {
        if (!started) return 0;
        if (!hosting) return 2;
        int count = 1;
        for (int i = 1; i < peers.length; ++i) if (peers[i] != null && peers[i].playing) count++;
        return count;
    }

    /** Sends what the core wrote and reads what arrived. Call between frames. */
    void pump(Core core) {
        if (ended) return;
        frame++;
        if (hosting && !started) {
            started = true;
            player = 0;
            core.start(0);
        }
        try {
            route(core, core.take());
            if (hosting) accept();
            else if (connecting != null) finishConnect();
        } catch (IOException error) {
            Logs.w("Link: " + (hosting ? "hosting" : "connecting") + " failed", error);
            end(core, hosting ? "Hosting stopped: " + error.getMessage() : "Could not reach your friend.");
            return;
        }
        for (Peer peer : allPeers()) {
            if (ended) return;
            if (peer == connecting) continue;
            if (read(core, peer)) write(core, peer);
        }
        ping(core);
    }

    /** Every five seconds, asks each linked player for an answer, so the log shows how slow the network is. */
    private void ping(Core core) {
        long now = System.nanoTime();
        if (now - lastPing < 5_000_000_000L) return;
        lastPing = now;
        for (Peer peer : peers) {
            if (peer == null || peer.closing || peer.stage != READY || !peer.playing || peer.pingSent != 0) continue;
            peer.pingSent = now;
            command(peer, PING_REQUEST, new byte[0]);
            write(core, peer);
        }
    }

    private void pinged(Peer peer) {
        if (peer.pingSent == 0) return;
        long millis = (System.nanoTime() - peer.pingSent) / 1_000_000;
        peer.pingSent = 0;
        peer.pingTotal += millis;
        peer.pingWorst = Math.max(peer.pingWorst, millis);
        if (++peer.pings < 6) return;
        Logs.i("Link: round trip to " + (peer.nick.isEmpty() ? "the host" : peer.nick) + " " + peer.pingTotal / peer.pings
                + " ms on average, " + peer.pingWorst + " ms at worst");
        peer.pingTotal = peer.pingWorst = 0;
        peer.pings = 0;
    }

    /**
     * The same while the core waits inside a frame. Only packets between players already linked are
     * handled; anything else waits for the next [pump], between frames.
     */
    void poll(Core core) {
        if (ended || !started) return;
        inside = true;
        try {
            route(core, core.take());
            for (Peer peer : peers) {
                if (peer == null || peer.closing || !peer.playing || ended) continue;
                if (read(core, peer)) write(core, peer);
            }
        } finally {
            inside = false;
        }
    }

    /** Leaves the link. Safe to call more than once. */
    void close(Core core) {
        if (started && core != null) core.stop();
        started = false;
        ended = true;
        stopAnswering();
        for (Peer peer : allPeers()) {
            if (peer.stage == READY && !peer.closing) {
                command(peer, DISCONNECT, new byte[0]);
                flushQuietly(peer);
            }
            quietly(peer.channel);
        }
        java.util.Arrays.fill(peers, null);
        waiting.clear();
        connecting = null;
        if (server != null) quietly(server);
        List<Runnable> actions = new ArrayList<>(onClose);
        onClose.clear();
        for (Runnable action : actions) action.run();
    }

    private List<Peer> allPeers() {
        List<Peer> all = new ArrayList<>(waiting);
        for (Peer peer : peers) if (peer != null && !all.contains(peer)) all.add(peer);
        if (connecting != null && !all.contains(connecting)) all.add(connecting);
        return all;
    }

    private void accept() throws IOException {
        SocketChannel channel;
        while ((channel = server.accept()) != null) {
            channel.configureBlocking(false);
            channel.setOption(StandardSocketOptions.TCP_NODELAY, true);
            Peer peer = new Peer(channel);
            if (freeSlot() == 0) {
                // RetroArch says so with this magic in place of its own.
                queue(peer, header(FULL, 0, 0));
                refuse(peer);
                continue;
            }
            waiting.add(peer);
        }
    }

    private int freeSlot() {
        for (int i = 1; i < peers.length; ++i) if (peers[i] == null) return i;
        return 0;
    }

    private void finishConnect() throws IOException {
        if (connecting.channel.finishConnect()) {
            Peer host = connecting;
            connecting = null;
            if (attempts > 1) Logs.i("Link: reached the host on try " + attempts);
            host.player = 0;
            peers[0] = host;
            // A client offers the lowest protocol, and its highest where a host would put a password salt.
            queue(host, header(MAGIC, HIGH_PROTOCOL, LOW_PROTOCOL));
        } else if (System.currentTimeMillis() > deadline) {
            throw new IOException("timed out after " + attempts + " tries");
        } else if (System.currentTimeMillis() - attempt > RETRY_MILLIS) {
            // A connection that hangs is dropped and tried afresh: a lost handshake on Wi-Fi or a
            // virtual phone's network can stall one connection while a new one goes straight through.
            quietly(connecting.channel);
            connecting = new Peer(dial(hostAddress));
            attempt = System.currentTimeMillis();
            attempts++;
        }
    }

    /** Sends the core's packets to whom they are for. */
    private void route(Core core, byte[] packets) {
        if (packets == null || !started) return;
        ByteBuffer all = ByteBuffer.wrap(packets);
        while (all.remaining() >= 6) {
            int to = all.getShort() & 0xFFFF, length = all.getInt();
            if (length < 0 || length > all.remaining()) break;
            byte[] data = new byte[length];
            all.get(data);
            if (!hosting) {
                // A friend sends everything to the host, naming who it is for.
                if (peers[0] != null) packet(peers[0], to, data);
            } else if (to == BROADCAST) {
                for (int i = 1; i < peers.length; ++i) if (playing(i)) packet(peers[i], 0, data);
            } else if (to > 0 && to < peers.length && playing(to)) {
                packet(peers[to], 0, data);
            }
        }
        for (Peer peer : allPeers()) write(core, peer);
    }

    private boolean playing(int slot) {
        return peers[slot] != null && peers[slot].playing && !peers[slot].closing;
    }

    /** Reads and handles whole messages. False if the peer is gone. */
    private boolean read(Core core, Peer peer) {
        try {
            int count;
            while ((count = peer.channel.read(peer.in)) > 0) {
                if (!peer.in.hasRemaining()) grow(peer, peer.in.capacity() * 2);
            }
            // Handle what came before the end first: a refusal can arrive just before the host hangs up.
            boolean closed = count < 0;
            peer.in.flip();
            int needed = 0;
            while (!ended && !peer.closing) {
                int start = peer.in.position();
                if (peer.stage == WAIT_HEADER) {
                    if (peer.in.remaining() < 4) break;
                    int magic = peer.in.getInt(start);
                    if (!hosting && (magic == FULL || magic == DENIED)) {
                        end(core, magic == FULL ? "This link is full." : "The host did not let this phone join.");
                        return false;
                    }
                    if (magic != MAGIC && magic != POKE) {
                        if (hosting) throw new IOException("not a link");
                        throw new Refused("That is not an EOS or RetroArch host.");
                    }
                    if (peer.in.remaining() < 24) break;
                    int[] words = new int[6];
                    for (int i = 0; i < words.length; ++i) words[i] = peer.in.getInt();
                    header(core, peer, words);
                    continue;
                }
                if (peer.in.remaining() < 8) break;
                int command = peer.in.getInt(start), size = peer.in.getInt(start + 4);
                // A packet for the core carries the player number on top of its stated size.
                int extra = command == NETPACKET ? 4 : 0;
                if (size < 0 || size > MAX_COMMAND) throw new IOException("bad message");
                if (inside && command != NETPACKET && command != PING_REQUEST && command != PING_RESPONSE) break;
                if (peer.in.remaining() < 8 + extra + size) {
                    needed = 8 + extra + size;
                    break;
                }
                peer.in.position(start + 8);
                byte[] payload = new byte[extra + size];
                peer.in.get(payload);
                handle(core, peer, command, payload);
            }
            if (ended || peer.closing) return false;
            peer.in.compact();
            if (closed) throw new IOException("closed");
            if (needed > peer.in.capacity()) grow(peer, needed);
            return true;
        } catch (IOException error) {
            Logs.w("Link: lost " + (hosting ? "player " + peer.player : "the host") + " at stage " + peer.stage, error);
            if (!hosting && error instanceof Refused) {
                end(core, error.getMessage());
                return false;
            }
            lost(core, peer);
            return false;
        }
    }

    /** [in] is being filled; keeps what it holds. */
    private static void grow(Peer peer, int size) {
        ByteBuffer bigger = ByteBuffer.allocate(Math.max(size, peer.in.capacity()));
        peer.in.flip();
        bigger.put(peer.in);
        peer.in = bigger;
    }

    // The handshake. Each side sends a header; the client then its nickname; the host its nickname and
    // what it runs; the client what it runs; the host a player number. The client then asks to play,
    // and the host says it does.

    private void header(Core core, Peer peer, int[] words) throws IOException {
        if (hosting) {
            if (words[0] == POKE) {
                // RetroArch asking what this is, without joining.
                queue(peer, header(MAGIC, 0, HIGH_PROTOCOL));
                refuse(peer);
                return;
            }
            int high = words[3], low = words[4];
            int protocol = high == 0 ? low : Math.min(high, HIGH_PROTOCOL);
            if (protocol < LOW_PROTOCOL || protocol > HIGH_PROTOCOL) {
                Logs.w("Link: a friend's RetroArch speaks protocol " + low + " to " + high, null);
                queue(peer, header(MAGIC, 0, 0));
                refuse(peer);
                return;
            }
            peer.protocol = protocol;
            queue(peer, header(MAGIC, 0, protocol));
            peer.stage = WAIT_NICK;
            return;
        }
        int protocol = words[4];
        if (protocol < LOW_PROTOCOL || protocol > HIGH_PROTOCOL) {
            throw new Refused("That host's RetroArch is too old or too new to link with EOS. Update RetroArch.");
        }
        if (words[3] != 0) {
            throw new Refused("That host has a netplay password. Turn it off in RetroArch to link with EOS.");
        }
        peer.protocol = protocol;
        command(peer, NICK, name(game.nick()));
        peer.stage = WAIT_NICK;
    }

    private void handle(Core core, Peer peer, int command, byte[] payload) throws IOException {
        switch (command) {
            case NAK, DISCONNECT -> {
                if (!hosting) {
                    end(core, peer.stage == READY && started ? "The host ended the link."
                            : "The host did not let this phone join.");
                } else lost(core, peer);
                return;
            }
            case PING_REQUEST -> {
                command(peer, PING_RESPONSE, new byte[0]);
                return;
            }
            case PING_RESPONSE -> {
                pinged(peer);
                return;
            }
            case ALLOW_PAUSING, LATENCY_FRAMES -> { return; }
            default -> { }
        }
        if (peer.stage == WAIT_NICK) {
            if (command != NICK || payload.length != NAME) throw new IOException("bad nickname");
            if (hosting) {
                peer.nick = uniqueNick(text(payload, 0, NAME));
                command(peer, NICK, name(game.nick()));
                command(peer, INFO, info());
            }
            peer.stage = WAIT_INFO;
        } else if (peer.stage == WAIT_INFO) {
            if (command != INFO) throw new IOException("bad info");
            if (payload.length != 4 + 2 * NAME) {
                throw new Refused("That host has no game running. Start the game in RetroArch first.");
            }
            String theirCore = text(payload, 4, NAME), version = text(payload, 4 + NAME, NAME);
            String problem = null;
            if (!theirCore.equalsIgnoreCase(game.core())) {
                problem = "Your friend is playing on " + (theirCore.isEmpty() ? "another core" : theirCore)
                        + ". In RetroArch, start the game with the gpSP core.";
            } else if (!version.equalsIgnoreCase(game.protocol())) {
                problem = "Your friend's gpSP is a different version, which cannot link with this one. Update RetroArch.";
            }
            if (problem != null) {
                Logs.w("Link: friend runs " + theirCore + " " + version + ", this phone " + game.core() + " " + game.protocol(), null);
                if (!hosting) throw new Refused(problem);
                refuse(peer);
                return;
            }
            if (hosting) welcome(peer);
            else {
                command(peer, INFO, info());
                peer.stage = WAIT_SYNC;
            }
        } else if (peer.stage == WAIT_SYNC) {
            if (command != SYNC || payload.length < SYNC_SIZE) throw new IOException("bad sync");
            int number = ByteBuffer.wrap(payload).getInt(4) & 0x7FFFFFFF;
            if (number <= 0 || number >= 32) throw new IOException("bad player number");
            player = number;
            peer.stage = READY;
            // Share mode and controllers do not matter with the packet interface.
            command(peer, PLAY, new byte[4]);
        } else if (hosting) {
            ready(core, peer, command, payload);
        } else {
            readyAtClient(core, peer, command, payload);
        }
    }

    /** On the host: the friend's game matches, so it gets a player number. */
    private void welcome(Peer peer) {
        int slot = freeSlot();
        if (slot == 0) {
            command(peer, MODE_REFUSED, ByteBuffer.allocate(4).putInt(2).array());
            refuse(peer);
            return;
        }
        waiting.remove(peer);
        peer.player = slot;
        peers[slot] = peer;
        ByteBuffer sync = ByteBuffer.allocate(SYNC_SIZE);
        sync.putInt(frame).putInt(slot);
        // Each controller port keeps its joypad; RetroArch hands these to its core.
        for (int i = 0; i < DEVICES; ++i) sync.putInt(JOYPAD);
        sync.put(new byte[DEVICES]);
        for (int i = 0; i < DEVICES; ++i) sync.putInt(0);
        sync.put(name(peer.nick));
        command(peer, SYNC, sync.array());
        if (peer.protocol >= 6) {
            command(peer, ALLOW_PAUSING, ByteBuffer.allocate(4).putInt(1).array());
            command(peer, LATENCY_FRAMES, new byte[8]);
        }
        peer.stage = READY;
    }

    private void ready(Core core, Peer peer, int command, byte[] payload) {
        if (command == PLAY && !peer.playing) {
            if (!core.joined(peer.player)) {
                command(peer, MODE_REFUSED, new byte[4]);
                refuse(peer);
                peers[peer.player] = null;
                return;
            }
            peer.playing = true;
            command(peer, MODE, mode(peer, true));
            for (int i = 1; i < peers.length; ++i) {
                if (i != peer.player && playing(i)) command(peers[i], MODE, mode(peer, false));
            }
            String who = peer.nick.isEmpty() ? "A friend" : peer.nick;
            listener.event(who + " joined. " + players() + " players linked.", false);
        } else if (command == SPECTATE && peer.playing) {
            lost(core, peer);
        } else if (command == NETPACKET && peer.playing && payload.length >= 4) {
            int to = ByteBuffer.wrap(payload).getInt() & 0xFFFF;
            relay(core, peer.player, to, java.util.Arrays.copyOfRange(payload, 4, payload.length));
        }
    }

    private void readyAtClient(Core core, Peer peer, int command, byte[] payload) {
        if (command == MODE && payload.length == MODE_SIZE) {
            int mode = ByteBuffer.wrap(payload).getInt(4);
            if ((mode & MODE_YOU) == 0) return;
            if ((mode & MODE_PLAYING) != 0 && !started) {
                started = true;
                peer.playing = true;
                core.start(player);
                listener.event("Linked with your friend. Meet them upstairs in a Pokémon Center.", false);
            } else if ((mode & MODE_PLAYING) == 0 && started) {
                end(core, "The host stopped this phone playing.");
            }
        } else if (command == MODE_REFUSED) {
            end(core, "The host did not let this phone join. The link may be full.");
        } else if (command == NETPACKET && started && payload.length >= 4) {
            int from = ByteBuffer.wrap(payload).getInt() & 0xFFFF;
            core.receive(java.util.Arrays.copyOfRange(payload, 4, payload.length), from);
        }
    }

    /** On the host: a friend's packet, for the host, one other friend or everyone. */
    private void relay(Core core, int from, int to, byte[] data) {
        if (to == BROADCAST || to == 0) core.receive(data, from);
        for (int i = 1; i < peers.length; ++i) {
            if (i == from || !playing(i)) continue;
            if (to == BROADCAST || to == i) packet(peers[i], from, data);
        }
    }

    private byte[] info() {
        ByteBuffer info = ByteBuffer.allocate(4 + 2 * NAME);
        info.putInt(game.crc()).put(name(game.core())).put(name(game.protocol()));
        return info.array();
    }

    private byte[] mode(Peer peer, boolean you) {
        ByteBuffer mode = ByteBuffer.allocate(MODE_SIZE);
        int bits = (peer.playing ? MODE_PLAYING : 0) | (you ? MODE_YOU : 0) | peer.player;
        mode.putInt(frame + 1).putInt(bits).putInt(0).put(new byte[DEVICES]).put(name(peer.nick));
        return mode.array();
    }

    private String uniqueNick(String wanted) {
        String base = wanted.isBlank() ? "Friend" : wanted.trim();
        String nick = base;
        for (int n = 2; taken(nick); ++n) {
            String suffix = " (" + n + ")";
            nick = base.substring(0, Math.min(base.length(), NAME - 1 - suffix.length())) + suffix;
        }
        return nick;
    }

    private boolean taken(String nick) {
        if (nick.equals(game.nick())) return true;
        for (Peer peer : peers) if (peer != null && nick.equals(peer.nick)) return true;
        return false;
    }

    private static ByteBuffer header(int magic, int salt, int protocol) {
        ByteBuffer header = ByteBuffer.allocate(24);
        header.putInt(magic).putInt(PLATFORM).putInt(0).putInt(salt).putInt(protocol).putInt(implementation());
        header.flip();
        return header;
    }

    /** RetroArch's pseudo-hash of its version; a different one only brings a warning. */
    private static int implementation() {
        String version = "EOS";
        int result = 0, i = 0;
        for (; i < version.length(); ++i) result ^= version.charAt(i) << (i & 0xF);
        return result ^ (HIGH_PROTOCOL << (i & 0xF));
    }

    /** A fixed-size, zero-filled C string. */
    private static byte[] name(String text) {
        return fixed(text, NAME);
    }

    private static byte[] fixed(String text, int size) {
        byte[] out = new byte[size];
        byte[] bytes = (text == null ? "" : text).getBytes(StandardCharsets.UTF_8);
        System.arraycopy(bytes, 0, out, 0, Math.min(bytes.length, size - 1));
        return out;
    }

    private static String text(byte[] data, int offset, int size) {
        int end = offset;
        while (end < offset + size && end < data.length && data[end] != 0) end++;
        return new String(data, offset, end - offset, StandardCharsets.UTF_8);
    }

    private void command(Peer peer, int command, byte[] payload) {
        ByteBuffer message = ByteBuffer.allocate(8 + payload.length);
        message.putInt(command).putInt(payload.length).put(payload).flip();
        queue(peer, message);
    }

    /** A packet for the core: [who] is the receiver from a friend, or the sender from the host. */
    private void packet(Peer peer, int who, byte[] data) {
        if (data.length > MAX_DATA) return;
        ByteBuffer message = ByteBuffer.allocate(12 + data.length);
        message.putInt(NETPACKET).putInt(data.length).putInt(who).put(data).flip();
        queue(peer, message);
    }

    private static void queue(Peer peer, ByteBuffer message) {
        peer.out.add(message);
        peer.queued += message.remaining();
    }

    /** Sends what is queued, then hangs up. */
    private void refuse(Peer peer) {
        peer.closing = true;
        flushQuietly(peer);
        waiting.remove(peer);
        quietly(peer.channel);
    }

    private static void flushQuietly(Peer peer) {
        try {
            peer.channel.configureBlocking(true);
            peer.channel.socket().setSoTimeout(1000);
            while (!peer.out.isEmpty()) {
                peer.channel.write(peer.out.peek());
                if (!peer.out.peek().hasRemaining()) peer.out.poll();
            }
        } catch (IOException | RuntimeException ignored) {
            // The friend left already.
        }
    }

    private void write(Core core, Peer peer) {
        if (peer.closing || peer == connecting) return;
        try {
            while (!peer.out.isEmpty()) {
                ByteBuffer next = peer.out.peek();
                int sent = peer.channel.write(next);
                peer.queued -= sent;
                if (next.hasRemaining()) break;
                peer.out.poll();
            }
            if (peer.queued > MAX_QUEUED) throw new IOException("too slow");
        } catch (IOException error) {
            lost(core, peer);
        }
    }

    private void lost(Core core, Peer peer) {
        if (peer.closing || inside) return;
        peer.closing = true;
        quietly(peer.channel);
        waiting.remove(peer);
        if (peer == connecting) connecting = null;
        if (!hosting) {
            end(core, started ? "The link to your friend was lost." : "Could not reach your friend.");
            return;
        }
        if (peer.player > 0 && peers[peer.player] == peer) {
            peers[peer.player] = null;
            if (peer.playing) {
                peer.playing = false;
                core.left(peer.player);
                for (int i = 1; i < peers.length; ++i) if (playing(i)) command(peers[i], MODE, mode(peer, false));
                String who = peer.nick.isEmpty() ? "A friend" : peer.nick;
                listener.event(who + " left. " + players() + (players() == 1 ? " player" : " players") + " linked.", false);
            }
        }
    }

    private void end(Core core, String message) {
        if (ended) return;
        close(core);
        listener.event(message, true);
    }

    private static void quietly(java.io.Closeable closeable) {
        try {
            closeable.close();
        } catch (IOException ignored) {
            // Already closed.
        }
    }

    // Finding the host, as RetroArch does on a LAN: friends ask everyone on the network who hosts,
    // and hosts answer with where they are and what they run. Typing the address is the fallback.

    private void startAnswering() {
        byte[] answer = advert();
        answerer = new Thread(() -> {
            try (DatagramSocket socket = new DatagramSocket(null)) {
                answerSocket = socket;
                socket.setReuseAddress(true);
                socket.bind(new InetSocketAddress(DISCOVERY_PORT));
                byte[] buffer = new byte[64];
                while (!Thread.currentThread().isInterrupted()) {
                    DatagramPacket query = new DatagramPacket(buffer, buffer.length);
                    socket.receive(query);
                    if (query.getLength() != 4 || ByteBuffer.wrap(buffer).getInt() != QUERY) continue;
                    if (isMine(query.getAddress())) continue;
                    socket.send(new DatagramPacket(answer, answer.length, query.getSocketAddress()));
                }
            } catch (IOException error) {
                if (!Thread.currentThread().isInterrupted()) Logs.w("Link: friends cannot find this phone; they can type its address", error);
            }
        }, "eos-link-answerer");
        answerer.setDaemon(true);
        answerer.start();
    }

    private byte[] advert() {
        ByteBuffer ad = ByteBuffer.allocate(AD_SIZE);
        ad.putInt(ANSWER).putInt(game.crc()).putInt(port()).putInt(0);
        ad.put(name(game.nick())).put(name("EOS Android")).put(name(game.core())).put(name(game.coreVersion()))
                .put(name("EOS")).put(fixed(game.content(), 256)).put(fixed("N/A", 256));
        return ad.array();
    }

    private void stopAnswering() {
        if (answerer != null) answerer.interrupt();
        if (answerSocket != null) answerSocket.close();
        answerer = null;
        answerSocket = null;
    }

    private static List<InetAddress> broadcastAddresses() {
        List<InetAddress> all = new ArrayList<>();
        for (InterfaceAddress address : localAddresses()) {
            if (address.getBroadcast() != null && !all.contains(address.getBroadcast())) all.add(address.getBroadcast());
        }
        try {
            all.add(InetAddress.getByName("255.255.255.255"));
        } catch (IOException ignored) {
            // Cannot happen for a literal address.
        }
        return all;
    }

    private static List<InterfaceAddress> localAddresses() {
        List<InterfaceAddress> all = new ArrayList<>();
        try {
            for (NetworkInterface network : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!network.isUp() || network.isLoopback()) continue;
                for (InterfaceAddress address : network.getInterfaceAddresses()) {
                    if (address.getAddress() instanceof Inet4Address && address.getAddress().isSiteLocalAddress()) {
                        all.add(address);
                    }
                }
            }
        } catch (IOException ignored) {
            // No network.
        }
        return all;
    }

    /** This phone's addresses on local networks, for a friend to type in. */
    static List<String> addresses() {
        List<String> all = new ArrayList<>();
        for (InterfaceAddress address : localAddresses()) all.add(address.getAddress().getHostAddress());
        return all;
    }

    /** A host found on the network. [linkable] is false for a RetroArch host on another core. */
    record Host(String label, InetSocketAddress address, boolean linkable) {
        @Override public String toString() {
            return label + " (" + address.getAddress().getHostAddress() + ")" + (linkable ? "" : " – not on gpSP");
        }
    }

    /**
     * Asks for hosts for [millis], on its own thread, telling [found] about each new one; then [done]
     * runs. Both are called on the finder's thread.
     */
    static Thread find(long millis, Consumer<Host> found, Runnable done) {
        Thread finder = new Thread(() -> {
            Map<String, Host> seen = new LinkedHashMap<>();
            try (DatagramSocket socket = new DatagramSocket()) {
                socket.setBroadcast(true);
                socket.setSoTimeout(250);
                byte[] query = ByteBuffer.allocate(4).putInt(QUERY).array();
                byte[] buffer = new byte[AD_SIZE + 64];
                long end = System.currentTimeMillis() + millis, nextAsk = 0;
                while (System.currentTimeMillis() < end && !Thread.currentThread().isInterrupted()) {
                    if (System.currentTimeMillis() >= nextAsk) {
                        nextAsk = System.currentTimeMillis() + 1000;
                        for (InetAddress target : broadcastAddresses()) {
                            try {
                                socket.send(new DatagramPacket(query, query.length, target, DISCOVERY_PORT));
                            } catch (IOException ignored) {
                                // That network does not allow it; try the others.
                            }
                        }
                    }
                    DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                    try {
                        socket.receive(packet);
                    } catch (SocketTimeoutException quiet) {
                        continue;
                    }
                    if (packet.getLength() != AD_SIZE) continue;
                    ByteBuffer ad = ByteBuffer.wrap(buffer, 0, AD_SIZE);
                    if (ad.getInt(0) != ANSWER) continue;
                    int port = ad.getInt(8);
                    if (port <= 0 || port > 65535) continue;
                    InetSocketAddress address = new InetSocketAddress(packet.getAddress(), port);
                    String key = address.toString();
                    if (seen.containsKey(key) || isMine(packet.getAddress())) continue;
                    String nick = text(buffer, 16, NAME), frontend = text(buffer, 48, NAME);
                    String core = text(buffer, 80, NAME), content = text(buffer, 176, 256);
                    String who = nick.isEmpty() ? "A friend" : nick;
                    String what = content.isEmpty() || content.equals("N/A") ? "" : " – " + content;
                    String app = frontend.startsWith("EOS") ? "" : " on RetroArch";
                    Host host = new Host(who + app + what, address, core.toLowerCase(Locale.ROOT).equals("gpsp"));
                    seen.put(key, host);
                    found.accept(host);
                }
            } catch (IOException error) {
                Logs.w("Link: could not look for hosts", error);
            } finally {
                done.run();
            }
        }, "eos-link-finder");
        finder.setDaemon(true);
        finder.start();
        return finder;
    }

    private static boolean isMine(InetAddress address) {
        try {
            return NetworkInterface.getByInetAddress(address) != null;
        } catch (IOException error) {
            return false;
        }
    }
}
