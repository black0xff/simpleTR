import java.io.*;
import java.nio.file.*;
import java.util.*;

/** يحذف attribute المسمّى MethodParameters من ملفات .class (JDK 21 يكتبه فارغ الاسم فيُسقط D8 القديم). */
public class StripMP {
    public static void main(String[] a) throws Exception {
        final int[] n = {0};
        try (java.util.stream.Stream<Path> s = Files.walk(Paths.get(a[0]))) {
            s.filter(p -> p.toString().endsWith(".class")).forEach(p -> {
                try {
                    byte[] in = Files.readAllBytes(p);
                    byte[] out = strip(in);
                    if (out != null) { Files.write(p, out); n[0]++; }
                } catch (Exception e) { throw new RuntimeException(p.toString(), e); }
            });
        }
        System.out.println("MethodParameters stripped in " + n[0] + " class(es)");
    }

    static byte[] strip(byte[] b) throws IOException {
        DataInputStream in = new DataInputStream(new ByteArrayInputStream(b));
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        DataOutputStream out = new DataOutputStream(bo);
        out.writeInt(in.readInt()); out.writeShort(in.readUnsignedShort()); out.writeShort(in.readUnsignedShort());
        int cpn = in.readUnsignedShort(); out.writeShort(cpn);
        String[] utf = new String[cpn];
        for (int i = 1; i < cpn; i++) {
            int t = in.readUnsignedByte(); out.writeByte(t);
            switch (t) {
                case 1: { String s = in.readUTF(); utf[i] = s; out.writeUTF(s); break; }
                case 3: case 4: case 9: case 10: case 11: case 12: case 17: case 18:
                    out.writeInt(in.readInt()); break;
                case 5: case 6: out.writeLong(in.readLong()); i++; break;
                case 7: case 8: case 16: case 19: case 20: out.writeShort(in.readUnsignedShort()); break;
                case 15: out.writeByte(in.readUnsignedByte()); out.writeShort(in.readUnsignedShort()); break;
                default: throw new IOException("bad cp tag " + t);
            }
        }
        for (int i = 0; i < 3; i++) out.writeShort(in.readUnsignedShort()); // access, this, super
        int ic = in.readUnsignedShort(); out.writeShort(ic);
        for (int i = 0; i < ic; i++) out.writeShort(in.readUnsignedShort());
        boolean[] changed = {false};
        for (int pass = 0; pass < 2; pass++) { // fields ثم methods
            int cnt = in.readUnsignedShort(); out.writeShort(cnt);
            for (int i = 0; i < cnt; i++) {
                out.writeShort(in.readUnsignedShort()); out.writeShort(in.readUnsignedShort()); out.writeShort(in.readUnsignedShort());
                copyAttrs(in, out, utf, changed, pass == 1);
            }
        }
        copyAttrs(in, out, utf, changed, false);
        return changed[0] ? bo.toByteArray() : null;
    }

    static void copyAttrs(DataInputStream in, DataOutputStream out, String[] utf, boolean[] changed, boolean drop) throws IOException {
        int n = in.readUnsignedShort();
        List<byte[]> keep = new ArrayList<>(); List<Integer> names = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            int name = in.readUnsignedShort(); int len = in.readInt();
            byte[] data = new byte[len]; in.readFully(data);
            if (drop && "MethodParameters".equals(utf[name])) { changed[0] = true; continue; }
            names.add(name); keep.add(data);
        }
        out.writeShort(keep.size());
        for (int i = 0; i < keep.size(); i++) { out.writeShort(names.get(i)); out.writeInt(keep.get(i).length); out.write(keep.get(i)); }
    }
}
