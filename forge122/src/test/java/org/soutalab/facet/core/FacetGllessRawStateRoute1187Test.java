package org.soutalab.facet.core;

import org.junit.jupiter.api.Test;
import org.objectweb.asm.ClassReader;
import org.objectweb.asm.ClassVisitor;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * q-1187: glDrawBuffer/glReadBuffer/glLogicOp/glHint/glPrimitiveRestartIndex/
 * glDepthRange have GLSM seats and capture routes, but the raw LWJGL-native
 * surface answered them from VOID_NOOPS, so a mod calling them directly lost
 * the state while the GlStateManager spelling kept it. The static half pins
 * each native (and its ngl spelling) to the hint door of the same descriptor
 * with no surface-noop counting; the dynamic half drives the logic-op door
 * and reads the tracker back (GL_LOGIC_OP_MODE 0x0BF0).
 */
class FacetGllessRawStateRoute1187Test {

    private static final String HINT = "org/soutalab/facet/core/FacetGllessHint.";

    @Test
    void rawStateNativesRouteToTheHint() {
        List<String> calls = transformAndCollect("org.lwjgl.opengl.GL11C",
                syntheticClass("org/lwjgl/opengl/GL11C",
                        new String[] {"glDrawBuffer", "(I)V"},
                        new String[] {"nglDrawBuffer", "(I)V"},
                        new String[] {"glReadBuffer", "(I)V"},
                        new String[] {"nglReadBuffer", "(I)V"},
                        new String[] {"glLogicOp", "(I)V"},
                        new String[] {"nglLogicOp", "(I)V"},
                        new String[] {"glHint", "(II)V"},
                        new String[] {"nglHint", "(II)V"},
                        new String[] {"glPrimitiveRestartIndex", "(I)V"},
                        new String[] {"nglPrimitiveRestartIndex", "(I)V"},
                        new String[] {"glDepthRange", "(DD)V"},
                        new String[] {"nglDepthRange", "(DD)V"}));
        if (calls == null) {
            return;
        }
        assertEquals(2, Collections.frequency(calls, HINT + "glDrawBuffer (I)V"));
        assertEquals(2, Collections.frequency(calls, HINT + "glReadBuffer (I)V"));
        assertEquals(2, Collections.frequency(calls, HINT + "glLogicOp (I)V"));
        assertEquals(2, Collections.frequency(calls, HINT + "glHint (II)V"));
        assertEquals(2, Collections.frequency(calls, HINT + "glPrimitiveRestartIndex (I)V"));
        assertEquals(2, Collections.frequency(calls, HINT + "glDepthRange (DD)V"));
        assertTrue(calls.stream().noneMatch(c -> c.contains("noteSurfaceNoop")),
                "routed state setters must not be counted as surface no-ops: " + calls);
        assertTrue(calls.stream().noneMatch(c -> c.contains("noteUnrouted")),
                "routed state setters must not reach the unrouted fallback: " + calls);
    }

    @Test
    void logicOpDoorReachesTheTracker() {
        var exec = org.soutalab.facet.glcompat.backend.DirectGlExecutor.EXECUTOR;
        int prev = exec.getInteger(0x0BF0); // GL_LOGIC_OP_MODE
        try {
            FacetGllessHint.glLogicOp(0x150A); // GL_INVERT
            assertEquals(0x150A, exec.getInteger(0x0BF0),
                    "FacetGllessHint.glLogicOp must reach the state tracker");
        } finally {
            FacetGllessHint.glLogicOp(prev == 0 ? 0x1503 : prev); // GL_COPY default
        }
    }

    private static List<String> transformAndCollect(String className, byte[] input) {
        byte[] result = new FacetGllessNativeTransformer().transform(className, null, input);
        if (!asm9VisitorsSupported()) {
            assertSame(input, result,
                    "with no ASM9 support the native transformer must fail open");
            return null;
        }
        assertTrue(result != input, "the transformer rewrote the synthetic class");
        return methodCalls(result);
    }

    private static byte[] syntheticClass(String internalName, String[]... natives) {
        ClassWriter writer = new ClassWriter(0);
        writer.visit(Opcodes.V1_8, Opcodes.ACC_PUBLIC, internalName, null,
                "java/lang/Object", null);
        for (String[] nativeMethod : natives) {
            MethodVisitor method = writer.visitMethod(
                    Opcodes.ACC_PUBLIC | Opcodes.ACC_STATIC | Opcodes.ACC_NATIVE,
                    nativeMethod[0], nativeMethod[1], null, null);
            method.visitEnd();
        }
        writer.visitEnd();
        return writer.toByteArray();
    }

    private static boolean asm9VisitorsSupported() {
        try {
            new ClassVisitor(9 << 16, null) {
            };
            return true;
        } catch (IllegalArgumentException unsupported) {
            return false;
        }
    }

    private static List<String> methodCalls(byte[] bytes) {
        List<String> calls = new ArrayList<>();
        new ClassReader(bytes).accept(new ClassVisitor(Opcodes.ASM5) {
            @Override
            public MethodVisitor visitMethod(int access, String name, String descriptor,
                                             String signature, String[] exceptions) {
                return new MethodVisitor(Opcodes.ASM5) {
                    @Override
                    public void visitMethodInsn(int opcode, String owner, String calledName,
                                                String calledDescriptor, boolean isInterface) {
                        calls.add(owner + "." + calledName + " " + calledDescriptor);
                    }
                };
            }
        }, ClassReader.SKIP_DEBUG | ClassReader.SKIP_FRAMES);
        return calls;
    }
}
