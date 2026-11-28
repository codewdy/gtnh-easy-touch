package io.github.wdy.easytouch.core;

import net.minecraft.launchwrapper.IClassTransformer;
import org.objectweb.asm.*;
import org.objectweb.asm.tree.*;

/** Keep blockrenderer6343's frame-based rotation on the touch pointer while dragging. */
public final class StructurePreviewTransformer implements IClassTransformer {
    private static final String HOOK = "io/github/wdy/easytouch/nei/StructurePreviewTouch";
    public byte[] transform(String name, String transformedName, byte[] bytes) {
        if (bytes == null || !"blockrenderer6343.integration.nei.GuiMultiblockHandler".equals(transformedName)) return bytes;
        ClassNode cls = new ClassNode();
        new ClassReader(bytes).accept(cls, 0);
        for (Object item : cls.methods) {
            MethodNode method = (MethodNode) item;
            if (!method.name.equals("drawMultiblock") || !method.desc.equals("(I)V")) continue;
            int calls = 0, buttons = 0;
            for (AbstractInsnNode insn : method.instructions.toArray()) {
                if (!(insn instanceof MethodInsnNode)) continue;
                MethodInsnNode call = (MethodInsnNode) insn;
                if (call.owner.equals("codechicken/lib/gui/GuiDraw") && call.name.equals("getMousePosition")
                        && call.desc.equals("()Ljava/awt/Point;")) {
                    call.owner = HOOK;
                    call.name = "mousePosition";
                    calls++;
                } else if ((call.owner.equals("org/lwjgl/input/Mouse") || call.owner.equals("org/lwjglx/input/Mouse"))
                        && call.name.equals("isButtonDown") && call.desc.equals("(I)Z")) {
                    call.owner = HOOK;
                    buttons++;
                }
            }
            if (calls != 2 || buttons != 3) {
                System.out.println("[GTNH Easy Touch] Unsupported structure preview; touch hook not applied.");
                return bytes;
            }
            method.instructions.insert(new MethodInsnNode(Opcodes.INVOKESTATIC, HOOK, "beforeDraw", "()V", false));
            ClassWriter writer = new ClassWriter(ClassWriter.COMPUTE_MAXS);
            cls.accept(writer);
            return writer.toByteArray();
        }
        return bytes;
    }
}
