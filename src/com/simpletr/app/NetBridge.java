package com.simpletr.app;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.HttpsURLConnection;

/**
 * جسر شبكة محلي (HTTP + CONNECT) على 127.0.0.1.
 *
 * بيئة proot تشترك مع التطبيق في نفس مساحة الشبكة، لكن حل الأسماء داخلها (musl + resolv.conf)
 * يفشل كثيراً على أندرويد. هذا الجسر ينفّذ الاتصال من جهة التطبيق (حل أسماء أندرويد نفسه،
 * وعند فشله DNS-over-HTTPS) فتعمل أدوات مثل apk وpip وcurl وwget عبر متغيرات http_proxy/https_proxy.
 */
final class NetBridge {
    private NetBridge() {}

    private static final String LOOPBACK = "127.0.0.1";
    private static final int CONNECT_TIMEOUT_MS = 12000;
    private static final int IDLE_TIMEOUT_MS = 180000;
    private static final long DNS_TTL_MS = 5 * 60 * 1000L;

    private static final ExecutorService POOL = Executors.newCachedThreadPool(new ThreadFactory() {
        private final AtomicInteger n = new AtomicInteger();
        @Override public Thread newThread(Runnable r) {
            Thread t = new Thread(r, "net-bridge-" + n.incrementAndGet());
            t.setDaemon(true);
            return t;
        }
    });

    private static final Map<String, Object[]> DNS_CACHE = new ConcurrentHashMap<>();
    private static final Pattern IPV4 = Pattern.compile("^\\d{1,3}(\\.\\d{1,3}){3}$");
    private static final Pattern DOH_A = Pattern.compile(
            "\"type\"\\s*:\\s*1\\s*,[^}]*?\"data\"\\s*:\\s*\"(\\d{1,3}(?:\\.\\d{1,3}){3})\"");
    private static final String[] DOH_ENDPOINTS = {
        "https://1.1.1.1/dns-query?type=A&name=",
        "https://8.8.8.8/resolve?type=A&name=",
        "https://9.9.9.9:5053/dns-query?type=A&name="
    };

    private static ServerSocket server;
    private static volatile int port = -1;

    private static volatile String hostsBlock = "";
    private static volatile long hostsBlockTime = 0;

    /** يشغّل الجسر إن لم يكن يعمل ويعيد رقم المنفذ، أو -1 عند الفشل. */
    static synchronized int ensureStarted() {
        if (server != null && !server.isClosed() && port > 0) return port;
        try {
            server = new ServerSocket(0, 128, InetAddress.getByAddress(new byte[]{127, 0, 0, 1}));
            port = server.getLocalPort();
            final ServerSocket ss = server;
            Thread t = new Thread(new Runnable() {
                @Override public void run() { acceptLoop(ss); }
            }, "net-bridge-accept");
            t.setDaemon(true);
            t.start();
        } catch (Exception e) {
            port = -1;
            server = null;
        }
        return port;
    }

    static int getPort() {
        return port;
    }

    static String proxyUrl() {
        int p = ensureStarted();
        return p > 0 ? "http://" + LOOPBACK + ":" + p : null;
    }

    // ------------------------------------------------------------------ خادم الوكيل

    private static void acceptLoop(ServerSocket ss) {
        while (!ss.isClosed()) {
            try {
                final Socket c = ss.accept();
                POOL.execute(new Runnable() {
                    @Override public void run() { handle(c); }
                });
            } catch (IOException e) {
                if (ss.isClosed()) break;
            } catch (Throwable ignored) {}
        }
    }

    private static void handle(Socket client) {
        Socket upstream = null;
        try {
            client.setSoTimeout(IDLE_TIMEOUT_MS);
            client.setTcpNoDelay(true);
            InputStream cin = new BufferedInputStream(client.getInputStream(), 8192);
            OutputStream cout = client.getOutputStream();

            byte[] head = readHead(cin);
            if (head == null) { closeQuiet(client); return; }
            String headStr = new String(head, StandardCharsets.ISO_8859_1);
            int eol = headStr.indexOf("\r\n");
            String first = eol > 0 ? headStr.substring(0, eol) : headStr;
            String[] parts = first.split(" ");
            if (parts.length < 3) {
                cout.write("HTTP/1.1 400 Bad Request\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                closeQuiet(client);
                return;
            }
            String method = parts[0];
            String target = parts[1];

            if ("CONNECT".equalsIgnoreCase(method)) {
                String host;
                int p = 443;
                int colon = target.lastIndexOf(':');
                if (colon > 0) {
                    host = target.substring(0, colon);
                    try { p = Integer.parseInt(target.substring(colon + 1)); } catch (NumberFormatException ignored) {}
                } else {
                    host = target;
                }
                if (host.startsWith("[") && host.endsWith("]")) host = host.substring(1, host.length() - 1);
                try {
                    upstream = open(host, p);
                } catch (Exception e) {
                    cout.write(("HTTP/1.1 502 Bad Gateway\r\nConnection: close\r\n\r\n").getBytes(StandardCharsets.ISO_8859_1));
                    cout.flush();
                    closeQuiet(client);
                    return;
                }
                cout.write("HTTP/1.1 200 Connection Established\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                cout.flush();
                pipe(client, cin, upstream);
                return;
            }

            // طلب HTTP عادي بصيغة absolute-URI
            URL u;
            try {
                u = new URL(target);
            } catch (Exception e) {
                cout.write("HTTP/1.1 400 Bad Request\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                closeQuiet(client);
                return;
            }
            int p = u.getPort() > 0 ? u.getPort() : 80;
            try {
                upstream = open(u.getHost(), p);
            } catch (Exception e) {
                cout.write("HTTP/1.1 502 Bad Gateway\r\nConnection: close\r\n\r\n".getBytes(StandardCharsets.ISO_8859_1));
                cout.flush();
                closeQuiet(client);
                return;
            }
            String path = u.getFile();
            if (path == null || path.isEmpty()) path = "/";

            StringBuilder req = new StringBuilder();
            req.append(method).append(' ').append(path).append(' ').append(parts[2]).append("\r\n");
            String[] lines = headStr.split("\r\n");
            boolean hasHost = false;
            for (int i = 1; i < lines.length; i++) {
                String l = lines[i];
                if (l.isEmpty()) continue;
                String lower = l.toLowerCase();
                if (lower.startsWith("proxy-") || lower.startsWith("connection:") || lower.startsWith("keep-alive:")) continue;
                if (lower.startsWith("host:")) hasHost = true;
                req.append(l).append("\r\n");
            }
            if (!hasHost) req.append("Host: ").append(u.getHost()).append(p == 80 ? "" : ":" + p).append("\r\n");
            req.append("Connection: close\r\n\r\n");
            upstream.getOutputStream().write(req.toString().getBytes(StandardCharsets.ISO_8859_1));
            upstream.getOutputStream().flush();
            pipe(client, cin, upstream);
        } catch (Throwable t) {
            closeQuiet(upstream);
            closeQuiet(client);
        }
    }

    /** يقرأ ترويسة الطلب حتى \r\n\r\n دون قراءة أي بايت من الجسم. */
    private static byte[] readHead(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(512);
        int state = 0;
        int b;
        while ((b = in.read()) != -1) {
            bos.write(b);
            if (bos.size() > 32768) return null;
            if (b == '\r' && (state == 0 || state == 2)) state++;
            else if (b == '\n' && (state == 1 || state == 3)) state++;
            else state = (b == '\r') ? 1 : 0;
            if (state == 4) return bos.toByteArray();
        }
        return null;
    }

    private static void pipe(final Socket client, final InputStream cin, final Socket upstream) {
        final AtomicInteger remaining = new AtomicInteger(2);
        final Runnable done = new Runnable() {
            @Override public void run() {
                if (remaining.decrementAndGet() == 0) {
                    closeQuiet(client);
                    closeQuiet(upstream);
                }
            }
        };
        try {
            upstream.setSoTimeout(IDLE_TIMEOUT_MS);
            upstream.setTcpNoDelay(true);
        } catch (Exception ignored) {}
        POOL.execute(new Runnable() {
            @Override public void run() {
                try {
                    copy(cin, upstream.getOutputStream());
                } catch (Throwable ignored) {
                } finally {
                    try { upstream.shutdownOutput(); } catch (Throwable ignored) {}
                    done.run();
                }
            }
        });
        try {
            copy(upstream.getInputStream(), client.getOutputStream());
        } catch (Throwable ignored) {
        } finally {
            try { client.shutdownOutput(); } catch (Throwable ignored) {}
            done.run();
        }
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) != -1) {
            out.write(buf, 0, n);
            out.flush();
        }
    }

    private static void closeQuiet(Socket s) {
        if (s == null) return;
        try { s.close(); } catch (Throwable ignored) {}
    }

    // ------------------------------------------------------------------ الاتصال وحل الأسماء

    private static Socket open(String host, int port) throws IOException {
        InetAddress[] addrs = resolve(host);
        IOException last = null;
        int tried = 0;
        for (InetAddress a : addrs) {
            if (tried++ >= 4) break;
            Socket s = new Socket();
            try {
                s.connect(new InetSocketAddress(a, port), CONNECT_TIMEOUT_MS);
                return s;
            } catch (IOException e) {
                last = e;
                closeQuiet(s);
            }
        }
        throw last != null ? last : new IOException("no address for " + host);
    }

    static boolean isIpLiteral(String host) {
        return IPV4.matcher(host).matches() || host.indexOf(':') >= 0;
    }

    /** يحل الاسم: نظام أندرويد أولاً، ثم DNS-over-HTTPS. عناوين IPv4 قبل IPv6. */
    static InetAddress[] resolve(String host) throws IOException {
        if (isIpLiteral(host)) return InetAddress.getAllByName(host);
        String key = host.toLowerCase();
        Object[] hit = DNS_CACHE.get(key);
        if (hit != null && System.currentTimeMillis() - (Long) hit[0] < DNS_TTL_MS) {
            return (InetAddress[]) hit[1];
        }
        InetAddress[] res = null;
        try {
            res = InetAddress.getAllByName(host);
        } catch (Exception ignored) {}
        if (res == null || res.length == 0) {
            res = dohResolve(host);
        }
        if (res == null || res.length == 0) {
            throw new java.net.UnknownHostException(host);
        }
        List<InetAddress> sorted = new ArrayList<>();
        for (InetAddress a : res) if (a instanceof Inet4Address) sorted.add(a);
        for (InetAddress a : res) if (!(a instanceof Inet4Address)) sorted.add(a);
        InetAddress[] out = sorted.toArray(new InetAddress[0]);
        DNS_CACHE.put(key, new Object[]{System.currentTimeMillis(), out});
        return out;
    }

    private static InetAddress[] dohResolve(String host) {
        for (String ep : DOH_ENDPOINTS) {
            HttpsURLConnection c = null;
            try {
                c = (HttpsURLConnection) new URL(ep + java.net.URLEncoder.encode(host, "UTF-8")).openConnection();
                c.setConnectTimeout(5000);
                c.setReadTimeout(6000);
                c.setRequestProperty("Accept", "application/dns-json");
                if (c.getResponseCode() != 200) continue;
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                try (InputStream in = c.getInputStream()) {
                    byte[] buf = new byte[4096];
                    int n;
                    while ((n = in.read(buf)) != -1) bos.write(buf, 0, n);
                }
                Matcher m = DOH_A.matcher(bos.toString("UTF-8"));
                List<InetAddress> list = new ArrayList<>();
                while (m.find()) {
                    String[] o = m.group(1).split("\\.");
                    byte[] raw = new byte[4];
                    boolean ok = true;
                    for (int i = 0; i < 4; i++) {
                        int v = Integer.parseInt(o[i]);
                        if (v > 255) { ok = false; break; }
                        raw[i] = (byte) v;
                    }
                    if (ok) list.add(InetAddress.getByAddress(host, raw));
                }
                if (!list.isEmpty()) return list.toArray(new InetAddress[0]);
            } catch (Throwable ignored) {
            } finally {
                if (c != null) c.disconnect();
            }
        }
        return null;
    }

    // ------------------------------------------------------------------ /etc/hosts

    /**
     * يحل أسماء المواقع الشائعة من جهة التطبيق ويعيدها بصيغة /etc/hosts،
     * فتعمل حتى لو فشل DNS داخل proot. النتيجة تُخزَّن 10 دقائق.
     */
    static String hostsBlockFor(final String[] hosts) {
        long now = System.currentTimeMillis();
        if (!hostsBlock.isEmpty() && now - hostsBlockTime < 10 * 60 * 1000L) return hostsBlock;
        List<Future<String>> futures = new ArrayList<>();
        for (final String h : hosts) {
            futures.add(POOL.submit(new Callable<String>() {
                @Override public String call() {
                    try {
                        InetAddress[] a = resolve(h);
                        for (InetAddress x : a) {
                            if (x instanceof Inet4Address) return x.getHostAddress() + " " + h;
                        }
                    } catch (Throwable ignored) {}
                    return null;
                }
            }));
        }
        StringBuilder sb = new StringBuilder();
        long deadline = System.currentTimeMillis() + 9000;
        for (Future<String> f : futures) {
            try {
                long left = Math.max(200, deadline - System.currentTimeMillis());
                String line = f.get(left, TimeUnit.MILLISECONDS);
                if (line != null) sb.append(line).append('\n');
            } catch (Throwable t) {
                f.cancel(true);
            }
        }
        String res = sb.toString();
        if (!res.isEmpty()) {
            hostsBlock = res;
            hostsBlockTime = now;
        }
        return res;
    }

    static List<String> uniq(List<String> in) {
        List<String> out = new ArrayList<>();
        for (String s : in) if (s != null && !s.isEmpty() && !out.contains(s)) out.add(s);
        return Collections.unmodifiableList(out);
    }
}
