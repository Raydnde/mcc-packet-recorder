package mccpacketrec;

import io.netty.channel.Channel;
import io.netty.util.AttributeKey;
import java.io.BufferedWriter;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStreamWriter;
import java.io.Writer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Base64;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.zip.GZIPOutputStream;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.SharedConstants;
import net.minecraft.client.Minecraft;

/**
 * Every packet of every MCC Island connection, both ways, one file per connection:
 * {@code <gameDir>/packet-recordings/<time>.jsonl.gz}. Connections to any other server are not recorded at all.
 * Line 1 is meta; then {@code {t, dir, state, type, b64}} per packet, {@code t} in ms since the connection's first
 * packet, {@code dir} in|out, {@code state} the protocol (login, configuration, play), {@code type} the packet type id,
 * {@code b64} the packet as on the wire (id varint first, then the body; after decompression and decryption).
 *
 * <p>Completeness: every frame of the connection from the login hello on, in order per direction. A frame the client
 * could not decode is still recorded, as type {@code undecoded} with an {@code err} field. A connection MCC transfers
 * elsewhere is followed (meta server {@code transfer:<host>}). Each connection is tied to its own Netty channel and
 * file, and the file is closed (gzip trailer written) when the channel closes, so connections never mix.
 *
 * <p>Privacy: no IP address is written (meta holds the host name only). Blanked to an empty body (the line itself
 * stays): the login key (encrypted shared secret), cookies (server-issued, may be session tokens) and custom payloads on
 * channels named like a secret or token. Your Mojang access token never travels over this connection, so it cannot be
 * recorded. Your name, UUID, skin and chat signing public key are in the stream, as the server sees them.
 *
 * <p>Written by one thread, gzip sync-flushed about every second, so a file cut off by a crash still reads to its last
 * second (read with zlib.decompressobj(31), complete lines only). On exit the whole queue is written first.
 */
public final class Rec {
	private Rec() {}

	/** file == null: stop. line == null: close file. */
	private record Item(Path file, String line) {}

	private static final class Conn {
		final Path file;
		final long t0;
		Conn(Path file, long t0) { this.file = file; this.t0 = t0; }
	}

	/** Set on a channel at its login hello: its recording, or NONE when it is not MCC Island. */
	private static final AttributeKey<Conn> CONN = AttributeKey.valueOf("mccpacketrec:conn");
	private static final Conn NONE = new Conn(null, 0);

	private static final String VERSION = FabricLoader.getInstance().getModContainer("mccpacketrec")
		.map(c -> c.getMetadata().getVersion().getFriendlyString()).orElse("?");
	private static final Set<String> BLANK = Set.of("minecraft:key", "minecraft:store_cookie", "minecraft:cookie_response");
	private static final LinkedBlockingQueue<Item> QUEUE = new LinkedBlockingQueue<>();
	private static final Path DIR = FabricLoader.getInstance().getGameDir().resolve("packet-recordings");
	/** An MCC connection was told to transfer: the next connection belongs to MCC too, whatever its address. */
	private static volatile boolean transferPending;
	private static final Thread WRITER;

	static {
		WRITER = new Thread(Rec::write, "mccpacketrec writer");
		WRITER.setDaemon(true);
		WRITER.start();
		// On exit: let the writer drain the whole queue and close every file, then stop.
		Runtime.getRuntime().addShutdownHook(new Thread(() -> { QUEUE.add(new Item(null, null)); try { WRITER.join(30_000); } catch (InterruptedException ignored) {} }));
	}

	/** Never throws: a recorder bug must not disconnect the player or crash the game. */
	public static void packet(Channel ch, String dir, String state, String type, byte[] raw, String err) {
		try {
			record(ch, dir, state, type, raw, err);
		} catch (Throwable t) {
			warn("dropped a packet: " + t);
		}
	}

	private static final java.util.concurrent.atomic.AtomicInteger WARNINGS = new java.util.concurrent.atomic.AtomicInteger();

	/** stderr (the game log), at most 20 times per session so a full disk cannot flood the log. */
	static void warn(String msg) {
		int n = WARNINGS.incrementAndGet();
		if (n <= 20) System.err.println("[mccpacketrec] " + msg + (n == 20 ? " (further warnings suppressed)" : ""));
	}

	private static void record(Channel ch, String dir, String state, String type, byte[] raw, String err) {
		if (state.equals("handshake") || state.equals("status")) return;
		Conn c = ch.attr(CONN).get();
		// A connection starts at the client's login hello: record it only if it goes to MCC Island.
		if (c == null && dir.equals("out") && type.equals("minecraft:hello")) c = begin(ch);
		if (c == null || c == NONE) return;
		if (BLANK.contains(type) || type.endsWith(":custom_payload") && secretChannel(raw)) raw = new byte[0];
		if (dir.equals("in") && type.equals("minecraft:transfer")) transferPending = true;
		long t = System.currentTimeMillis() - c.t0;
		QUEUE.add(new Item(c.file, "{\"t\":" + t + ",\"dir\":\"" + dir + "\",\"state\":\"" + state + "\",\"type\":\"" + esc(type) + "\",\"b64\":\""
			+ Base64.getEncoder().encodeToString(raw) + "\"" + (err == null ? "" : ",\"err\":\"" + esc(err) + "\"") + "}\n"));
	}

	private static synchronized Conn begin(Channel ch) {
		Object addr = ch.remoteAddress();
		String host = mccHost(addr);
		if (host == null && transferPending) host = addr instanceof InetSocketAddress a ? "transfer:" + norm(a.getHostString()) : "transfer";
		transferPending = false;
		if (host == null) {
			ch.attr(CONN).set(NONE);
			return NONE;
		}
		long t0 = System.currentTimeMillis();
		String name = LocalDateTime.now().format(DateTimeFormatter.ofPattern("yyyy-MM-dd_HH-mm-ss-SSS"));
		Path file = DIR.resolve(name + ".jsonl.gz");
		for (int i = 2; Files.exists(file); i++) file = DIR.resolve(name + "_" + i + ".jsonl.gz");
		Conn c = new Conn(file, t0);
		QUEUE.add(new Item(file, "{\"meta\":{\"mod\":\"mccpacketrec " + esc(VERSION) + "\",\"minecraft\":\"" + SharedConstants.getCurrentVersion().name()
			+ "\",\"protocol\":" + SharedConstants.getProtocolVersion() + ",\"server\":\"" + esc(host) + "\",\"start\":" + t0
			+ ",\"format\":\"{t ms since start, dir in|out, state, type, b64 = packet id varint + body as on the wire; empty b64 = blanked secret; type undecoded + err = frame the client could not decode}\"}}\n"));
		ch.attr(CONN).set(c);
		Path f = file;
		ch.closeFuture().addListener(x -> QUEUE.add(new Item(f, null)));
		return c;
	}

	/** The MCC Island host name connected to (lower case), or null if this is not MCC Island. */
	private static String mccHost(Object addr) {
		if (addr instanceof InetSocketAddress a && isMcc(a.getHostString())) return norm(a.getHostString());
		try {
			var s = Minecraft.getInstance().getCurrentServer();
			if (s != null && isMcc(s.ip)) return norm(s.ip);
		} catch (Throwable ignored) {}
		return null;
	}

	/** Testing only: -Dmccpacketrec.extraHosts=localhost,... records those hosts as well. */
	private static final Set<String> EXTRA = Set.of(System.getProperty("mccpacketrec.extraHosts", "").toLowerCase(Locale.ROOT).split(","));

	private static boolean isMcc(String host) {
		String h = norm(host);
		return h.equals("mccisland.net") || h.endsWith(".mccisland.net") || !h.isEmpty() && EXTRA.contains(h);
	}

	/** Lower case, port and trailing dot removed: "Play.MCCIsland.net.:25565" -> "play.mccisland.net". */
	private static String norm(String host) {
		if (host == null) return "";
		String h = host.trim().toLowerCase(Locale.ROOT);
		int colon = h.lastIndexOf(':');
		if (colon > 0 && h.indexOf(':') == colon) h = h.substring(0, colon);
		while (h.endsWith(".")) h = h.substring(0, h.length() - 1);
		return h;
	}

	/** custom_payload: id varint, then the channel as a varint-length UTF-8 string. */
	private static boolean secretChannel(byte[] raw) {
		try {
			int i = 0;
			while ((raw[i++] & 0x80) != 0) {}
			int len = 0, shift = 0;
			byte b;
			do { b = raw[i++]; len |= (b & 0x7f) << shift; shift += 7; } while ((b & 0x80) != 0);
			String ch = new String(raw, i, Math.min(len, raw.length - i), StandardCharsets.UTF_8).toLowerCase(Locale.ROOT);
			return ch.contains("secret") || ch.contains("token") || ch.contains("auth") || ch.contains("password");
		} catch (RuntimeException e) {
			return true; // unparseable: blank it to be safe
		}
	}

	private static String esc(String s) {
		StringBuilder b = new StringBuilder(s.length());
		for (char c : s.toCharArray()) {
			if (c == '"' || c == '\\') b.append('\\').append(c);
			else if (c < 0x20) b.append(String.format("\\u%04x", (int) c));
			else b.append(c);
		}
		return b.toString();
	}

	private static void write() {
		Map<Path, Writer> open = new HashMap<>();
		long flushed = System.currentTimeMillis();
		while (true) {
			Item it = null;
			try {
				it = QUEUE.poll(250, TimeUnit.MILLISECONDS);
			} catch (InterruptedException e) {
				it = new Item(null, null);
			}
			if (it != null && it.file == null) {
				for (Writer w : open.values()) close(w);
				return;
			}
			if (it != null && it.line == null) {
				Writer w = open.remove(it.file);
				if (w != null) close(w);
			} else if (it != null) {
				try {
					Writer w = open.get(it.file);
					if (w == null) {
						Files.createDirectories(DIR);
						// append: a file is only ever opened once, but never truncate one by accident
						w = new BufferedWriter(new OutputStreamWriter(new GZIPOutputStream(new FileOutputStream(it.file.toFile(), true), 1 << 16, true), StandardCharsets.UTF_8), 1 << 16);
						open.put(it.file, w);
					}
					w.write(it.line);
				} catch (Exception e) { // also runtime errors: the writer must never stop
					warn(it.file.getFileName() + ": " + e);
				}
			}
			if (System.currentTimeMillis() - flushed > 1000) {
				for (Writer w : open.values()) {
					try { w.flush(); } catch (Exception e) { warn(String.valueOf(e)); }
				}
				flushed = System.currentTimeMillis();
			}
		}
	}

	private static void close(Writer w) {
		try { w.close(); } catch (Exception e) { warn(String.valueOf(e)); }
	}
}
