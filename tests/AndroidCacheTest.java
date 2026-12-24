package com.jinjin.maafast;

import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

public class AndroidCacheTest {
    private static int passed;
    private static void check(boolean ok, String label) {
        if (!ok) throw new AssertionError(label);
        System.out.println("PASS " + (++passed) + " " + label);
    }
    private static void put(File f, int value) throws Exception {
        Files.write(f.toPath(), new byte[]{(byte)value});
    }
    private static int read(File f) throws Exception { return Files.readAllBytes(f.toPath())[0]; }
    private static void valid(File f) throws Exception {
        if (read(f) != 9) throw new IOException("simulated bad signature");
    }
    public static void main(String[] args) throws Exception {
        Path root = Files.createDirectory(new File(args[0]).toPath());
        File cache = root.toFile();
        File dir = Files.createDirectory(root.resolve("verified-apks")).toFile();
        File old = new File(dir,"MaaMeow-v0.28.1-arm64-v8a.apk");
        File latest = new File(dir,"MaaMeow-v0.30.2-arm64-v8a.apk");
        File end = new File(dir,"MaaEnd-android-arm64-v8a-v3.7.0-rc.1.apk");
        File other = new File(dir,"manual.apk");
        File part = new File(dir, old.getName()+".part");
        File input = new File(dir,".incoming-meow.apk");
        File elsewhere = new File(cache, old.getName());
        put(latest, 3); put(old, 2); put(end, 4); put(other, 1); put(part, 8); put(elsewhere, 7);
        old.setLastModified(System.currentTimeMillis()+50000);
        UpdateCache.sweep(cache,"meow",AndroidCacheTest::read);
        check(latest.exists() && !old.exists() && !part.exists(), "version beats timestamp; obsolete part removed");
        check(end.exists() && other.exists() && elsewhere.exists(), "other product, unknown package and outside file preserved");
        UpdateCache.sweep(cache,"end",AndroidCacheTest::read);
        check(end.isFile(), "MaaEnd preview is recognized");
        String name = "MaaMeow-v0.31.0-arm64-v8a.apk";
        try { UpdateCache.obtain(cache,"meow",name,1,f->put(f,0),AndroidCacheTest::valid); throw new AssertionError(); }
        catch(IOException wanted) {}
        check(read(latest)==3 && !input.exists(), "verification failure preserves previous cache");
        try { UpdateCache.obtain(cache,"meow",name,1,f->{put(new File(f+".part"),1);throw new IOException();},AndroidCacheTest::valid); throw new AssertionError(); }
        catch(IOException wanted) {}
        check(latest.exists() && !new File(input+".part").exists(), "interruption removes partial download");
        File current=UpdateCache.obtain(cache,"meow",name,1,f->put(f,9),AndroidCacheTest::valid);
        check(read(current)==9 && !latest.exists() && end.isFile(), "promote one verified package per product");
        UpdateCache.obtain(cache,"meow",name,1,f->{throw new AssertionError("redownload");},AndroidCacheTest::valid);
        check(current.isFile(), "verified package reused");
        put(current,2);
        UpdateCache.obtain(cache,"meow",name,1,f->put(f,9),AndroidCacheTest::valid);
        check(read(current)==9,"bad equal-size cache repaired");
        try { UpdateCache.obtain(cache,"end","../other.apk",1,f->put(f,1),AndroidCacheTest::valid); throw new AssertionError(); }
        catch(IOException wanted) {}
        check(!new File(cache,"other.apk").exists(),"reject path traversal");
        File override = new File(cache,"MaaResource-main.zip");
        put(override,1);
        for (String n : Arrays.asList("prev_overlay.pak","maa_overlay.pak","MaaResource-main.zip.part","maa_overlay.pak.tmp.301","my.pak"))
            put(new File(cache,n),2);
        UpdateCache.cleanResources(cache,override);
        check(override.isFile() && new File(cache,"my.pak").isFile() && !new File(cache,"prev_overlay.pak").exists()
                && !new File(cache,"maa_overlay.pak.tmp.301").exists(),"clean resources, protect provided archive and other files");
        UpdateCache.cleanResources(cache,null);
        check(!override.exists() && current.isFile() && end.isFile(),"no resource intermediates after operation");
        File log=new File(cache,"resource_update.log");
        Files.write(log.toPath(),new byte[UpdateCache.LOG_LIMIT]);
        UpdateCache.append(cache,"ready");
        check(log.length()==6,"bounded log");
        CountDownLatch start=new CountDownLatch(1), resume=new CountDownLatch(1);
        AtomicReference<Throwable> err=new AtomicReference<>();
        Thread fetch=new Thread(()->{
            try { UpdateCache.obtain(cache,"meow","MaaMeow-v0.33.0-x64.apk",1,
                f->{put(f,9);start.countDown();resume.await(4,TimeUnit.SECONDS);},AndroidCacheTest::valid); }
            catch(Throwable e){err.set(e);}
        });
        fetch.start();
        check(start.await(4,TimeUnit.SECONDS),"in-flight download");
        Thread sweep=new Thread(()->{try{UpdateCache.sweep(cache,"meow",AndroidCacheTest::read);}catch(Exception e){err.set(e);}});
        sweep.start(); resume.countDown(); fetch.join(); sweep.join();
        check(err.get()==null && !current.exists() && new File(dir,"MaaMeow-v0.33.0-x64.apk").isFile(),
                "activity recreation cannot discard an in-flight download");
        System.out.println("Android retention tests passed: " + passed);
    }
}
