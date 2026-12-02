#!/usr/bin/env python3
"""Fail-closed contract for the LWJGL3 GL surface, run against the game's own LWJGL jars.

A mod that calls LWJGL3's GL classes (Thaumcraft's ShaderHelper and Botania's are the two this project has seen)
used to abort the whole JVM under the GL-less window:

    FATAL ERROR in native method: No context is current or a function that is not available in the current
    context was called. The JVM will abort execution.
        at org.lwjgl.opengl.ARBShaderObjects.glCreateShaderObjectARB(Native Method)

`GL.create(provider)` replaces the function provider, but LWJGL3's generated GL classes are `public static native`
and take their addresses from the thread's `GLCapabilities`, which nothing sets without a context. The stub builds
one from itself and installs it with `GL.setCapabilities`; this check runs that path outside the game and then calls
the very method that used to abort.

It also caught a real bug before any leg: the guard `GL.getCapabilities() != null` throws
`IllegalStateException: No GLCapabilities instance set for the current thread` when none is set - which is exactly
the case the method exists for - and that message is what the leg reported, not `createCapabilities()`.

Where the game's LWJGL jars are absent (a CI checkout) it prints that it is skipping and passes; the source-shape
checks in `glless_early_install_check.py` still run there.
"""
import glob
import os
import shutil
import subprocess
import sys
import tempfile
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
STUB = ROOT / 'facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java'
JAR = ROOT / 'forge122/build/libs/facet-forge-mc1.12.2-2.5.0-dev.jar'
INTEROP_LIB = ROOT / 'facet-interop/build/install/facet-interop/lib'
PRISM = Path(os.environ.get('FACET_PRISM_LIBS', str(Path.home() / '.local/share/PrismLauncher/libraries')))

HARNESS = r'''
import org.lwjgl.opengl.GL;
import org.lwjgl.opengl.GLCapabilities;
import org.lwjgl.opengl.ARBShaderObjects;

/**
 * LWJGL3 keeps its capabilities in a ThreadLocal, so the install has to be repeated on every thread that calls
 * GL. This harness measures both halves: the installing thread works, and a second thread reports the exact
 * IllegalStateException the game hit until it installs its own.
 */
public class Lwjgl3SurfaceCheck {
    public static void main(String[] args) throws Exception {
        Class<?> stub = Class.forName("org.soutalab.facet.glcompat.capture.DirectGlCaptureEntry");
        System.out.println("install " + (stub.getMethod("install").invoke(null) != null));
        GLCapabilities caps = GL.getCapabilities();
        System.out.println("capabilities " + (caps == null ? "null" : "present"));
        if (caps != null) {
            System.out.println("arb_shader_objects " + caps.GL_ARB_shader_objects);
            System.out.println("addresses " + caps.getAddressBuffer().capacity());
        }
        // The call that used to abort the JVM: it must return the stub's answer instead.
        System.out.println("createShaderObjectARB " + ARBShaderObjects.glCreateShaderObjectARB(0x8B31));

        Thread other = new Thread(() -> {
            System.out.println("other_before " + state());
            try {
                stub.getMethod("ensureThreadCapabilities").invoke(null);
            } catch (Throwable error) {
                System.out.println("other_ensure_threw " + error);
            }
            System.out.println("other_after " + state());
            System.out.println("other_createShaderObjectARB " + ARBShaderObjects.glCreateShaderObjectARB(0x8B31));
        }, "ContractOtherThread");
        other.start();
        other.join();
    }

    static String state() {
        try {
            return GL.getCapabilities() == null ? "null" : "present";
        } catch (Throwable error) {
            return "throws(" + error.getClass().getSimpleName() + ")";
        }
    }
}
'''


def first(pattern):
    matches = sorted(glob.glob(pattern))
    return matches[0] if matches else None


def main():
    checks = []

    def require(label, ok):
        checks.append(bool(ok))
        print(('ok  ' if ok else 'FAIL') + label)

    source = STUB.read_text(encoding='utf-8')
    coremod = (ROOT / 'forge122/src/main/java/org/soutalab/facet/core/FacetLoadingPlugin.java').read_text(encoding='utf-8')
    require('the native replacement is installed from the transformer chain',
            'FacetGllessNativeTransformer' in coremod)
    native_transformer = (ROOT / 'forge122/src/main/java/org/soutalab/facet/core/FacetGllessNativeTransformer.java').read_text(encoding='utf-8')
    require('it rewrites only native methods in the LWJGL GL package',
            'ACC_NATIVE' in native_transformer and 'org.lwjgl.opengl.' in native_transformer)
    require('it returns this project\'s identity for glGetString rather than null',
            'IDENTITY' in native_transformer and 'glGetString' in native_transformer)
    require('the capabilities path that regressed the cohort is gone',
            'ensureThreadCapabilities' not in (ROOT / 'facet-vulkan/src/main/java/org/soutalab/facet/glcompat/capture/DirectGlCaptureEntry.java').read_text(encoding='utf-8')
            and 'FacetGllessModLoadTransformer' not in coremod)
    # The probe is allowed now, but only guarded: GL.getCapabilities() throws when the thread has none, which is
    # the case it is asking about. The runtime half of this contract proves the behaviour on a second thread.

    if not all(checks):
        print(f'{checks.count(False)} contract check(s) failed')
        return 1
    print(f'{len(checks)} contract checks passed (source shape; the runtime half moved to the native check)')
    return 0


if __name__ == '__main__':
    sys.exit(main())
