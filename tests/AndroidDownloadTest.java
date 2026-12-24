package com.jinjin.maafast;

import java.io.*;
import java.net.*;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;

/** Run in its own JVM. The fake HTTPS handler never contacts the network. */
public final class AndroidDownloadTest {
    static final String URL_TEXT = "https://github.com/example/archive.apk";
    static final int SIZE = 16 * 1024 * 1024;
    static final byte[] PAYLOAD = new byte[SIZE];
    static final AtomicInteger probes = new AtomicInteger(), chunks = new AtomicInteger();
    static final AtomicInteger missed = new AtomicInteger(), retried = new AtomicInteger();
    static final CountDownLatch barrier = new CountDownLatch(Net.prefixes("").size() + 1);

    static final class Response extends HttpURLConnection {
        final boolean proxy;
        int start, end;

        Response(URL u, boolean proxy) { super(u); this.proxy = proxy; }
        public boolean usingProxy() { return proxy; }
        public void connect() {}
        public void disconnect() {}
        public int getResponseCode() throws IOException {
            String[] range = getRequestProperty("Range").substring(6).split("-");
            start = Integer.parseInt(range[0]);
            end = Integer.parseInt(range[1]);
            if (end == 524287 && start == 0) {
                probes.incrementAndGet();
                barrier.countDown();
                try {
                    if (!barrier.await(2, TimeUnit.SECONDS)) throw new IOException("serial probes");
                    Thread.sleep(proxy ? 15 : url.getHost().equals("github.com") ? 140 : 250);
                } catch (InterruptedException e) { throw new IOException(e); }
                if (!proxy && !url.getHost().equals("github.com")) return 503;
            } else {
                chunks.incrementAndGet();
                if (proxy && start == 0) { missed.incrementAndGet(); return 503; }
                if (!proxy && start == 0) retried.incrementAndGet();
            }
            return 206;
        }
        public String getHeaderField(String name) {
            return "Content-Range".equals(name) ? "bytes " + start + "-" + end + "/" + SIZE : null;
        }
        public InputStream getInputStream() {
            return new ByteArrayInputStream(PAYLOAD, start, end - start + 1);
        }
    }

    public static void main(String[] args) throws Exception {
        new Random(42).nextBytes(PAYLOAD);
        PAYLOAD[0] = 80; PAYLOAD[1] = 75; PAYLOAD[2] = 3; PAYLOAD[3] = 4;
        ProxySelector.setDefault(new ProxySelector() {
            public List<Proxy> select(URI uri) {
                return Collections.singletonList(new Proxy(Proxy.Type.HTTP, new InetSocketAddress("localhost", 8765)));
            }
            public void connectFailed(URI uri, SocketAddress addr, IOException error) {}
        });
        URL.setURLStreamHandlerFactory(protocol -> !"https".equals(protocol) ? null : new URLStreamHandler() {
            protected URLConnection openConnection(URL url) { return new Response(url, true); }
            protected URLConnection openConnection(URL url, Proxy proxy) { return new Response(url, false); }
        });
        File file = new File(args[0]);
        if (file.exists()) throw new IOException("test output must not exist");
        try {
            Downloader.downloadFast(URL_TEXT, file, "", SIZE, null);
            if (probes.get() != Net.prefixes("").size() + 1 || barrier.getCount() != 0)
                throw new AssertionError("expected a single concurrent round");
            if (chunks.get() != 9 || missed.get() != 1 || retried.get() != 1)
                throw new AssertionError("expected eight blocks plus one failed block retry");
            if (!Arrays.equals(PAYLOAD, Files.readAllBytes(file.toPath()))) throw new AssertionError("bad assembly");
            System.out.println("PASS concurrent routes=" + probes + ", eight blocks, one proxy failure, one direct retry, identical bytes");
        } finally { Files.deleteIfExists(file.toPath()); }
    }
}
