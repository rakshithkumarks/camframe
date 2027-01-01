import java.io.*;
import java.util.*;
import java.util.zip.*;

public class RepackApk {
    public static void main(String[] args) throws Exception {
        if (args.length != 4) {
            System.err.println("Usage: RepackApk <base.apk> <classes.dex> <libgo2rtc.so> <out.apk>");
            System.exit(1);
        }
        File baseApk = new File(args[0]);
        File dexFile = new File(args[1]);
        File soFile = new File(args[2]);
        File outApk = new File(args[3]);

        try (ZipFile zin = new ZipFile(baseApk);
             ZipOutputStream zout = new ZipOutputStream(new BufferedOutputStream(new FileOutputStream(outApk)))) {

            Enumeration<? extends ZipEntry> en = zin.entries();
            while (en.hasMoreElements()) {
                ZipEntry e = en.nextElement();
                String name = e.getName().replace('\\', '/');
                if (name.startsWith("META-INF/")) continue;
                if (name.equals("classes.dex") || name.equals("lib/arm64-v8a/libgo2rtc.so")) continue;

                byte[] data = readAll(zin.getInputStream(e));
                // Keep resources.arsc TRUE STORED (uncompressed) per Android R+ requirement
                if (name.equals("resources.arsc")) {
                    writeStored(zout, name, data);
                } else {
                    writeDeflated(zout, name, data);
                }
            }

            writeDeflated(zout, "classes.dex", readAll(new FileInputStream(dexFile)));
            // Keep native library TRUE STORED (uncompressed, ZIP method 0)
            writeStored(zout, "lib/arm64-v8a/libgo2rtc.so", readAll(new FileInputStream(soFile)));
        }
        System.out.println("RepackApk OK -> " + outApk.getAbsolutePath());
    }

    private static void writeStored(ZipOutputStream zout, String name, byte[] data) throws IOException {
        CRC32 crc = new CRC32();
        crc.update(data);
        ZipEntry ne = new ZipEntry(name);
        ne.setMethod(ZipEntry.STORED);
        ne.setSize(data.length);
        ne.setCompressedSize(data.length);
        ne.setCrc(crc.getValue());
        zout.putNextEntry(ne);
        zout.write(data);
        zout.closeEntry();
    }

    private static void writeDeflated(ZipOutputStream zout, String name, byte[] data) throws IOException {
        ZipEntry ne = new ZipEntry(name);
        ne.setMethod(ZipEntry.DEFLATED);
        zout.putNextEntry(ne);
        zout.write(data);
        zout.closeEntry();
    }

    private static byte[] readAll(InputStream in) throws IOException {
        try (InputStream is = in; ByteArrayOutputStream bos = new ByteArrayOutputStream()) {
            byte[] buf = new byte[16384];
            int n;
            while ((n = is.read(buf)) != -1) bos.write(buf, 0, n);
            return bos.toByteArray();
        }
    }
}
