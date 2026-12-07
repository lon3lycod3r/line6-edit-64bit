import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;
import java.io.*;
import java.util.*;
import java.util.zip.*;

/**
 * Rewrites Line6Edit.jar so it no longer needs the 32-bit native .jnilib files.
 * Every native method in the listed classes gets a Java body that forwards to
 * l6shim.Natives.<SimpleClassName>_<methodName>(...). Instance methods pass
 * "this" as the first argument (typed Object). L6StaticUtils.LoadLibrary is
 * made to report success without loading anything.
 */
public class Patcher {
    static final Set<String> TARGETS = new HashSet<>(Arrays.asList(
        "cmn/l6java/midi/L6MIDIJava/L6MIDIJava",
        "cmn/l6java/core/L6Dbg",
        "cmn/l6java/utils/L6EmbeddedUtils",
        "cmn/l6java/utils/platform/L6PlatformUtils"));
    static final String STATIC_UTILS = "cmn/l6java/utils/L6StaticUtils";
    static final String SHIM = "l6shim/Natives";

    public static void main(String[] a) throws Exception {
        try (ZipInputStream in = new ZipInputStream(new FileInputStream(a[0]));
             ZipOutputStream out = new ZipOutputStream(new FileOutputStream(a[1]))) {
            ZipEntry e;
            Set<String> seen = new HashSet<>();
            while ((e = in.getNextEntry()) != null) {
                String name = e.getName();
                byte[] data = in.readAllBytes();
                // Drop the old 32-bit native libraries; nothing loads them any more.
                if (name.endsWith(".jnilib.mac") || name.endsWith(".jnilib.win")) continue;
                if (!seen.add(name)) continue;
                if (name.endsWith(".class")) {
                    String cls = name.substring(0, name.length() - 6);
                    if (TARGETS.contains(cls)) data = patchNatives(data);
                    else if (cls.equals(STATIC_UTILS)) data = patchLoadLibrary(data);
                }
                out.putNextEntry(new ZipEntry(name));
                out.write(data);
                out.closeEntry();
            }
        }
    }

    static byte[] patchNatives(byte[] data) {
        ClassNode cn = read(data);
        String simple = cn.name.substring(cn.name.lastIndexOf('/') + 1);
        int count = 0;
        for (MethodNode m : cn.methods) {
            if ((m.access & Opcodes.ACC_NATIVE) == 0) continue;
            m.access &= ~Opcodes.ACC_NATIVE;
            boolean isStatic = (m.access & Opcodes.ACC_STATIC) != 0;
            Type mt = Type.getMethodType(m.desc);
            List<Type> params = new ArrayList<>();
            if (!isStatic) params.add(Type.getType(Object.class));
            params.addAll(Arrays.asList(mt.getArgumentTypes()));
            String shimDesc = Type.getMethodDescriptor(mt.getReturnType(), params.toArray(new Type[0]));
            InsnList il = new InsnList();
            int slot = 0;
            if (!isStatic) { il.add(new VarInsnNode(Opcodes.ALOAD, 0)); slot = 1; }
            for (Type t : mt.getArgumentTypes()) {
                il.add(new VarInsnNode(t.getOpcode(Opcodes.ILOAD), slot));
                slot += t.getSize();
            }
            il.add(new MethodInsnNode(Opcodes.INVOKESTATIC, SHIM, simple + "_" + m.name, shimDesc, false));
            il.add(new InsnNode(mt.getReturnType().getOpcode(Opcodes.IRETURN)));
            m.instructions = il;
            m.maxLocals = slot;
            m.maxStack = Math.max(2, slot + 2);
            count++;
        }
        System.out.println("patched " + count + " native methods in " + cn.name);
        return write(cn);
    }

    static byte[] patchLoadLibrary(byte[] data) {
        ClassNode cn = read(data);
        for (MethodNode m : cn.methods) {
            if (m.name.equals("LoadLibrary") && m.desc.startsWith("(Ljava/lang/Class;Ljava/lang/String;") && m.desc.endsWith(")Z")) {
                InsnList il = new InsnList();
                il.add(new InsnNode(Opcodes.ICONST_1));
                il.add(new InsnNode(Opcodes.IRETURN));
                m.instructions = il;
                m.tryCatchBlocks.clear();
                m.localVariables = null;
                m.maxStack = 1;
                System.out.println("patched LoadLibrary in " + cn.name);
            }
        }
        return write(cn);
    }

    static ClassNode read(byte[] b) {
        ClassNode cn = new ClassNode();
        new ClassReader(b).accept(cn, 0);
        return cn;
    }

    static byte[] write(ClassNode cn) {
        // Keep the original (old) class file version and compute frames only if needed.
        int flags = cn.version >= Opcodes.V1_7 ? ClassWriter.COMPUTE_FRAMES : ClassWriter.COMPUTE_MAXS;
        ClassWriter cw = new ClassWriter(flags);
        cn.accept(cw);
        return cw.toByteArray();
    }
}
