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
import java.util.Map;
import java.util.function.Consumer;

/**
 * Link play between phones on the same Wi-Fi or hotspot. One phone hosts and up to three join it;
 * the host passes on what its friends send to each other. Each phone runs its own game, and the core
 * says what to send: for third-generation Pokemon games, gpSP fakes the link cable or wireless adapter
 * and copes with network delay itself.
 *
 * <p>Everything but the finder runs on the emulator worker, between frames or while the core waits
 * inside one. Messages are a type byte, 16-bit sender and receiver, a 32-bit length, then the data.
 */
final class LinkSession {
    static final int PORT = 47320, BEACON_PORT = 47321;
    static final int MAX_PLAYERS = 4;
    private static final int BROADCAST = 0xFFFF;
    private static final byte HELLO = 1, WELCOME = 2, REFUSE = 3, DATA = 4;
    private static final String VERSION = "EOS-LINK 1";
    private static final String BEACON = "EOSLINK1";
    private static final int HEADER = 9, MAX_DATA = 64 * 1024;
    /** A friend whose phone stops reading is dropped once this much waits for it. */
    private static final int MAX_QUEUED = 1 << 20;
    private static final long CONNECT_MILLIS = 8000;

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

    private static final class Peer {
        final SocketChannel channel;
        ByteBuffer in = ByteBuffer.allocate(4096);
        final ArrayDeque<ByteBuffer> out = new ArrayDeque<>();
        int queued, player = -1;
        boolean closing;
        Peer(SocketChannel channel) { this.channel = channel; }
    }

    private final boolean hosting;
    private final String protocol;
    private final Listener listener;
    private ServerSocketChannel server;
    /** Host: friends by player number (1 to 3). Client: the host at 0. */
    private final Peer[] peers = new Peer[MAX_PLAYERS];
    private final List<Peer> waiting = new ArrayList<>();
    private Peer connecting;
    private long deadline;
    private int player = -1;
    private boolean started, ended;
    private Thread beacon;
    private boolean inside;

    private LinkSession(boolean hosting, String protocol, Listener listener) {
        this.hosting = hosting;
        this.protocol = protocol;
        this.listener = listener;
    }

    /** Starts hosting. [label] is what friends see in their list, such as the game's name. */
    static LinkSession host(String protocol, String label, Listener listener) throws IOException {
        LinkSession link = new LinkSession(true, protocol, listener);
        link.server = ServerSocketChannel.open();
        try {
            link.server.bind(new InetSocketAddress(PORT));
        } catch (IOException taken) {
            link.server.bind(new InetSocketAddress(0));
        }
        link.server.configureBlocking(false);
        link.startBeacon(label);
        return link;
    }

    static LinkSession join(InetSocketAddress host, String protocol, Listener listener) throws IOException {
        LinkSession link = new LinkSession(false, protocol, listener);
        SocketChannel channel = SocketChannel.open();
        channel.configureBlocking(false);
        channel.setOption(StandardSocketOptions.TCP_NODELAY, true);
        channel.connect(host);
        link.connecting = new Peer(channel);
        link.deadline = System.currentTimeMillis() + CONNECT_MILLIS;
        return link;
    }

    boolean hosting() { return hosting; }
    int port() { return server == null ? 0 : server.socket().getLocalPort(); }

    /** Everyone in the link, this phone included; 0 before a client is let in. */
    int players() {
        if (!started) return 0;
        if (!hosting) return 2;
        int count = 1;
        for (int i = 1; i < peers.length; ++i) if (peers[i] != null) count++;
        return count;
    }

    /** Sends what the core wrote and reads what arrived. Call between frames. */
    void pump(Core core) {
        if (ended) return;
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
            end(core, hosting ? "Hosting stopped: " + error.getMessage() : "Could not reach your friend's phone.");
            return;
        }
        for (Peer peer : allPeers()) {
            if (ended) return;
            if (peer == connecting) continue;
            if (read(core, peer)) write(core, peer);
        }
    }

    /**
     * The same while the core waits inside a frame. Only packets between players already linked are
     * handled; new friends, refusals and lost links wait for the next [pump], between frames.
     */
    void poll(Core core) {
        if (ended || !started) return;
        inside = true;
        try {
            route(core, core.take());
            for (Peer peer : peers) {
                if (peer == null || peer.closing || ended) continue;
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
        stopBeacon();
        for (Peer peer : allPeers()) quietly(peer.channel);
        java.util.Arrays.fill(peers, null);
        waiting.clear();
        connecting = null;
        if (server != null) quietly(server);
    }

    private List<Peer> allPeers() {
        List<Peer> all = new ArrayList<>(waiting);
        for (Peer peer : peers) if (peer != null) all.add(peer);
        if (connecting != null && !all.contains(connecting)) all.add(connecting);
        return all;
    }

    private void accept() throws IOException {
        SocketChannel channel;
        while ((channel = server.accept()) != null) {
            channel.configureBlocking(false);
            channel.setOption(StandardSocketOptions.TCP_NODELAY, true);
            waiting.add(new Peer(channel));
        }
    }

    private void finishConnect() throws IOException {
        if (connecting.channel.finishConnect()) {
            Peer host = connecting;
            connecting = null;
            host.player = 0;
            peers[0] = host;
            queue(host, HELLO, 0, 0, (VERSION + "\n" + protocol).getBytes(StandardCharsets.UTF_8));
        } else if (System.currentTimeMillis() > deadline) {
            throw new IOException("timed out");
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
                if (peers[0] != null) queue(peers[0], DATA, player, to, data);
            } else if (to == BROADCAST) {
                for (int i = 1; i < peers.length; ++i) if (peers[i] != null) queue(peers[i], DATA, 0, BROADCAST, data);
            } else if (to > 0 && to < peers.length && peers[to] != null) {
                queue(peers[to], DATA, 0, to, data);
            }
        }
        for (Peer peer : allPeers()) write(core, peer);
    }

    /** Reads and handles whole messages. False if the peer is gone. */
    private boolean read(Core core, Peer peer) {
        try {
            int count;
            while ((count = peer.channel.read(peer.in)) > 0) {
                if (!peer.in.hasRemaining()) grow(peer, peer.in.capacity() * 2);
            }
            // Handle what came before the end first: a refusal arrives just before the host hangs up.
            boolean closed = count < 0;
            peer.in.flip();
            int needed = 0;
            while (peer.in.remaining() >= HEADER) {
                int start = peer.in.position();
                byte type = peer.in.get();
                int from = peer.in.getShort() & 0xFFFF, to = peer.in.getShort() & 0xFFFF, length = peer.in.getInt();
                if (length < 0 || length > MAX_DATA + 256) throw new IOException("bad message");
                if (peer.in.remaining() < length) {
                    peer.in.position(start);
                    needed = HEADER + length;
                    break;
                }
                byte[] data = new byte[length];
                peer.in.get(data);
                handle(core, peer, type, from, to, data);
                if (ended || peer.closing) return false;
            }
            peer.in.compact();
            if (closed) throw new IOException("closed");
            if (needed > peer.in.capacity()) grow(peer, needed);
            return !peer.closing;
        } catch (IOException error) {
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

    private void handle(Core core, Peer peer, byte type, int from, int to, byte[] data) {
        if (hosting) {
            if (type == HELLO && peer.player < 0) welcome(core, peer, new String(data, StandardCharsets.UTF_8));
            else if (type == DATA && peer.player > 0) relay(core, peer.player, to, data);
            return;
        }
        if (type == WELCOME && !started) {
            started = true;
            player = to;
            core.start(player);
            listener.event("Linked with your friend. Meet them upstairs in a Pok\u00e9mon Center.", false);
        } else if (type == REFUSE && !inside) {
            end(core, new String(data, StandardCharsets.UTF_8));
        } else if (type == DATA && started) {
            core.receive(data, from);
        }
    }

    private void welcome(Core core, Peer peer, String hello) {
        String expected = VERSION + "\n" + protocol;
        if (!expected.equals(hello)) {
            refuse(peer, hello.startsWith("EOS-LINK") && !hello.startsWith(VERSION + "\n")
                    ? "Your friend has another version of EOS. Update both phones."
                    : "Your friend's game cannot link with this one.");
            return;
        }
        int free = 0;
        for (int i = 1; i < peers.length && free == 0; ++i) if (peers[i] == null) free = i;
        if (free == 0 || !core.joined(free)) {
            refuse(peer, "This link is full.");
            return;
        }
        waiting.remove(peer);
        peer.player = free;
        peers[free] = peer;
        queue(peer, WELCOME, 0, free, new byte[0]);
        listener.event("A friend joined. " + players() + " players linked.", false);
    }

    private void refuse(Peer peer, String reason) {
        queue(peer, REFUSE, 0, 0, reason.getBytes(StandardCharsets.UTF_8));
        peer.closing = true;
        try {
            peer.channel.configureBlocking(true);
            while (!peer.out.isEmpty()) {
                peer.channel.write(peer.out.peek());
                if (!peer.out.peek().hasRemaining()) peer.out.poll();
            }
        } catch (IOException ignored) {
            // The friend left already.
        }
        waiting.remove(peer);
        quietly(peer.channel);
    }

    /** On the host: a friend's packet, for the host, one other friend or everyone. */
    private void relay(Core core, int from, int to, byte[] data) {
        if (to == BROADCAST || to == 0) core.receive(data, from);
        for (int i = 1; i < peers.length; ++i) {
            if (i == from || peers[i] == null) continue;
            if (to == BROADCAST || to == i) queue(peers[i], DATA, from, to, data);
        }
    }

    private void queue(Peer peer, byte type, int from, int to, byte[] data) {
        ByteBuffer message = ByteBuffer.allocate(HEADER + data.length);
        message.put(type).putShort((short) from).putShort((short) to).putInt(data.length).put(data).flip();
        peer.out.add(message);
        peer.queued += message.remaining();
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
            end(core, started ? "The link to your friend was lost." : "Could not reach your friend's phone.");
            return;
        }
        if (peer.player > 0 && peers[peer.player] == peer) {
            peers[peer.player] = null;
            core.left(peer.player);
            listener.event("A friend left. " + players() + (players() == 1 ? " player" : " players") + " linked.", false);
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

    // Finding the host. It says where it is once a second on every network the phone is on, so a
    // phone sharing a hotspot is found too. Typing the address is the fallback.

    private void startBeacon(String label) {
        String message = BEACON + " " + port() + " " + label;
        beacon = new Thread(() -> {
            try (DatagramSocket socket = new DatagramSocket()) {
                socket.setBroadcast(true);
                byte[] bytes = message.getBytes(StandardCharsets.UTF_8);
                while (!Thread.currentThread().isInterrupted()) {
                    for (InetAddress target : broadcastAddresses()) {
                        try {
                            socket.send(new DatagramPacket(bytes, bytes.length, target, BEACON_PORT));
                        } catch (IOException ignored) {
                            // That network does not allow it; try the others.
                        }
                    }
                    Thread.sleep(1000);
                }
            } catch (IOException | InterruptedException ignored) {
                // Hosting ended.
            }
        }, "eos-link-beacon");
        beacon.setDaemon(true);
        beacon.start();
    }

    private void stopBeacon() {
        if (beacon != null) beacon.interrupt();
        beacon = null;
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

    /** A host found on the network. */
    record Host(String label, InetSocketAddress address) {
        @Override public String toString() { return label + " (" + address.getAddress().getHostAddress() + ")"; }
    }

    /**
     * Listens for hosts for [millis], on its own thread, telling [found] about each new one; then
     * [done] runs. Both are called on the finder's thread.
     */
    static Thread find(long millis, Consumer<Host> found, Runnable done) {
        Thread finder = new Thread(() -> {
            Map<String, Host> seen = new LinkedHashMap<>();
            try (DatagramSocket socket = new DatagramSocket(null)) {
                socket.setReuseAddress(true);
                socket.setBroadcast(true);
                socket.bind(new InetSocketAddress(BEACON_PORT));
                socket.setSoTimeout(300);
                long end = System.currentTimeMillis() + millis;
                byte[] buffer = new byte[512];
                while (System.currentTimeMillis() < end && !Thread.currentThread().isInterrupted()) {
                    DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                    try {
                        socket.receive(packet);
                    } catch (SocketTimeoutException quiet) {
                        continue;
                    }
                    String[] parts = new String(packet.getData(), 0, packet.getLength(), StandardCharsets.UTF_8).split(" ", 3);
                    if (parts.length < 3 || !BEACON.equals(parts[0])) continue;
                    int port;
                    try {
                        port = Integer.parseInt(parts[1]);
                    } catch (NumberFormatException bad) {
                        continue;
                    }
                    if (port <= 0 || port > 65535) continue;
                    InetSocketAddress address = new InetSocketAddress(packet.getAddress(), port);
                    String key = address.toString();
                    if (seen.containsKey(key) || isMine(packet.getAddress())) continue;
                    Host host = new Host(parts[2], address);
                    seen.put(key, host);
                    found.accept(host);
                }
            } catch (IOException error) {
                Logs.w("Link: could not listen for hosts", error);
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
