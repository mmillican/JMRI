import java.io.DataInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.net.URL;
import java.net.URLClassLoader;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.TreeSet;
import java.util.jar.JarEntry;
import java.util.jar.JarFile;

/**
 * Checks that every JMRI class, method and field the add-on JAR refers to exists in a JMRI
 * install, so a JAR built against one release can be checked against another without starting
 * JMRI. Run by {@code ant linkcheck}; usable on its own:
 *
 * <pre>java LinkCheck.java railops-sync.jar &lt;jmri.jar&gt; &lt;JMRI lib folder&gt;</pre>
 *
 * References to JMRI and the libraries it ships (Jackson, SLF4J and so on) are checked; the JDK
 * and the add-on's own classes are not. Reflection
 * (such as the color accessors in CarColor) is not seen here.
 */
public class LinkCheck {

    public static void main(String[] args) throws Exception {
        if (args.length < 2) {
            System.err.println("usage: java LinkCheck.java <add-on jar> <jar or folder of jars>...");
            System.exit(2);
        }
        List<URL> urls = new ArrayList<>();
        urls.add(new File(args[0]).toURI().toURL());
        for (int i = 1; i < args.length; i++) {
            File f = new File(args[i]);
            if (f.isDirectory()) {
                urls.add(f.toURI().toURL()); // a class folder, such as a JMRI build's target/classes
                File[] jars = f.listFiles((d, n) -> n.endsWith(".jar"));
                if (jars != null) {
                    for (File j : jars) {
                        urls.add(j.toURI().toURL());
                    }
                }
            } else {
                urls.add(f.toURI().toURL());
            }
        }
        TreeSet<String> missing = new TreeSet<>();
        int checked = 0;
        try (URLClassLoader loader = new URLClassLoader(urls.toArray(new URL[0]), null);
                JarFile jar = new JarFile(args[0])) {
            for (Enumeration<JarEntry> e = jar.entries(); e.hasMoreElements();) {
                JarEntry entry = e.nextElement();
                if (!entry.getName().endsWith(".class")) {
                    continue;
                }
                try (InputStream in = jar.getInputStream(entry)) {
                    for (String[] ref : references(in)) {
                        if (!external(ref[1])) {
                            continue;
                        }
                        checked++;
                        String problem = check(loader, ref);
                        if (problem != null) {
                            missing.add(problem + "  (from " + entry.getName() + ")");
                        }
                    }
                }
            }
        }
        System.out.println("Checked " + checked + " references to JMRI and its libraries");
        missing.forEach(m -> System.out.println("MISSING " + m));
        System.exit(missing.isEmpty() ? 0 : 1);
    }

    /** @return true for JMRI and the libraries it ships; false for the JDK and the add-on itself */
    static boolean external(String owner) {
        return !owner.startsWith("jmri/jmrit/railops/") && !owner.startsWith("java/")
                && !owner.startsWith("javax/") && !owner.startsWith("jdk/") && !owner.startsWith("sun/");
    }

    /** @return kind, owner, name, descriptor for each class, method and field reference */
    static List<String[]> references(InputStream raw) throws IOException {
        DataInputStream in = new DataInputStream(raw);
        in.readInt();
        in.readUnsignedShort();
        in.readUnsignedShort();
        int count = in.readUnsignedShort();
        int[] tag = new int[count];
        String[] utf = new String[count];
        int[] a = new int[count];
        int[] b = new int[count];
        for (int i = 1; i < count; i++) {
            tag[i] = in.readUnsignedByte();
            switch (tag[i]) {
                case 1: utf[i] = in.readUTF(); break;
                case 3: case 4: in.readInt(); break;
                case 5: case 6: in.readLong(); i++; break;
                case 7: case 8: case 16: case 19: case 20: a[i] = in.readUnsignedShort(); break;
                case 9: case 10: case 11: case 12: case 17: case 18:
                    a[i] = in.readUnsignedShort();
                    b[i] = in.readUnsignedShort();
                    break;
                case 15: in.readUnsignedByte(); in.readUnsignedShort(); break;
                default: throw new IOException("unknown constant pool tag " + tag[i]);
            }
        }
        List<String[]> refs = new ArrayList<>();
        for (int i = 1; i < count; i++) {
            if (tag[i] == 7) {
                String name = utf[a[i]];
                while (name.startsWith("[")) {
                    name = name.substring(1);
                }
                if (name.startsWith("L") && name.endsWith(";")) {
                    name = name.substring(1, name.length() - 1);
                } else if (name.length() == 1) {
                    continue; // an array of a primitive type, such as int[]
                }
                refs.add(new String[]{"class", name, null, null});
            } else if (tag[i] == 9 || tag[i] == 10 || tag[i] == 11) {
                String owner = utf[a[a[i]]];
                int nt = b[i];
                refs.add(new String[]{tag[i] == 9 ? "field" : "method", owner, utf[a[nt]], utf[b[nt]]});
            }
        }
        return refs;
    }

    static String check(ClassLoader loader, String[] ref) {
        Class<?> owner;
        try {
            owner = Class.forName(ref[1].replace('/', '.'), false, loader);
        } catch (ClassNotFoundException | LinkageError e) {
            return "class " + ref[1];
        }
        if (ref[0].equals("class")) {
            return null;
        }
        if (ref[0].equals("field")) {
            return hasField(owner, ref[2], ref[3]) ? null : "field " + ref[1] + "." + ref[2] + " " + ref[3];
        }
        return hasMethod(owner, ref[2], ref[3]) ? null : "method " + ref[1] + "." + ref[2] + ref[3];
    }

    static boolean hasField(Class<?> c, String name, String desc) {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            for (Field f : k.getDeclaredFields()) {
                if (f.getName().equals(name) && descriptor(f.getType()).equals(desc)) {
                    return true;
                }
            }
            for (Class<?> i : k.getInterfaces()) {
                if (hasField(i, name, desc)) {
                    return true;
                }
            }
        }
        return false;
    }

    static boolean hasMethod(Class<?> c, String name, String desc) {
        if (name.equals("<init>")) {
            for (Constructor<?> k : c.getDeclaredConstructors()) {
                if (descriptor(k.getParameterTypes(), void.class).equals(desc)) {
                    return true;
                }
            }
            return false;
        }
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            for (Method m : k.getDeclaredMethods()) {
                if (m.getName().equals(name) && descriptor(m.getParameterTypes(), m.getReturnType()).equals(desc)) {
                    return true;
                }
            }
            for (Class<?> i : k.getInterfaces()) {
                if (hasMethod(i, name, desc)) {
                    return true;
                }
            }
        }
        return c.isInterface() && hasMethod(Object.class, name, desc);
    }

    static String descriptor(Class<?>[] params, Class<?> ret) {
        StringBuilder sb = new StringBuilder("(");
        for (Class<?> p : params) {
            sb.append(descriptor(p));
        }
        return sb.append(')').append(descriptor(ret)).toString();
    }

    static String descriptor(Class<?> c) {
        if (c.isArray()) {
            return c.getName().replace('.', '/');
        }
        if (c == void.class) return "V";
        if (c == boolean.class) return "Z";
        if (c == byte.class) return "B";
        if (c == char.class) return "C";
        if (c == short.class) return "S";
        if (c == int.class) return "I";
        if (c == long.class) return "J";
        if (c == float.class) return "F";
        if (c == double.class) return "D";
        return "L" + c.getName().replace('.', '/') + ";";
    }
}
