package space.yuna.boost;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.util.CubicSpline;
import net.minecraft.util.KeyDispatchDataCodec;
import net.minecraft.util.Mth;
import net.minecraft.world.level.levelgen.DensityFunction;
import net.minecraft.world.level.levelgen.DensityFunctions;
import net.minecraft.world.level.levelgen.NoiseRouter;
import net.minecraft.world.level.levelgen.synth.NormalNoise;
import org.objectweb.asm.ClassWriter;
import org.objectweb.asm.Label;
import org.objectweb.asm.MethodVisitor;
import org.objectweb.asm.Opcodes;
import org.objectweb.asm.Type;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/* Verification compares raw result bits, treating all NaNs as equivalent. */
public final class DensityCompiler implements Opcodes {
    private static final Logger LOGGER = LoggerFactory.getLogger("Unium");
    /* Opt-in because additional function classes can make HotSpot dispatch megamorphic. */
    public static final boolean ENABLED = Boolean.getBoolean("unium.densityCompiler");
    public static final boolean VERIFY = BoostStats.verify || Boolean.getBoolean("unium.densityCompilerVerify");

    public static final LongAdder compiledRoots = new LongAdder();
    public static final LongAdder compiledHelpers = new LongAdder();
    public static final LongAdder compileFailures = new LongAdder();
    public static final LongAdder compileNanos = new LongAdder();
    public static final LongAdder verifyEqual = new LongAdder();
    public static final LongAdder verifyDifferent = new LongAdder();

    private static final AtomicInteger CLASS_SEQ = new AtomicInteger();
    private static final MethodHandles.Lookup LOOKUP = MethodHandles.lookup();

    private static final String OWNER = Type.getInternalName(DensityCompiler.class);
    private static final String BAKED_OWNER = Type.getInternalName(Baked.class);
    private static final String CTX_DESC = Type.getDescriptor(DensityFunction.FunctionContext.class);
    private static final String DF_DESC = Type.getDescriptor(DensityFunction.class);
    private static final String EVAL_DESC = "(III" + CTX_DESC + ")D";
    private static final String SPLINE_DESC = "(III" + CTX_DESC + ")F";
    private static final String CTOR_DESC = "([Ljava/lang/Object;" + DF_DESC + ")V";

    private static final MethodType CTOR_TYPE = MethodType.methodType(void.class, Object[].class, DensityFunction.class);

    private static final String SHIFT_CLASS = "net.minecraft.world.level.levelgen.DensityFunctions$Shift";
    private static final String SHIFTA_CLASS = "net.minecraft.world.level.levelgen.DensityFunctions$ShiftA";
    private static final String SHIFTB_CLASS = "net.minecraft.world.level.levelgen.DensityFunctions$ShiftB";
    private static volatile Method shiftOffsetNoiseMethod;

    private DensityCompiler() {
    }

    /* Keep this name outside CellDriver's external-compiler heuristic. */
    public abstract static class Baked implements DensityFunction {
        protected final Object[] refs;
        private final DensityFunction original;
        private final double minVal;
        private final double maxVal;

        protected Baked(Object[] refs, DensityFunction original) {
            this.refs = refs;
            this.original = original;
            this.minVal = original.minValue();
            this.maxVal = original.maxValue();
        }

        protected abstract double eval(int x, int y, int z, FunctionContext ctx);

        public DensityFunction original() {
            return this.original;
        }

        @Override
        public double compute(FunctionContext ctx) {
            double got = eval(ctx.blockX(), ctx.blockY(), ctx.blockZ(), ctx);
            if (VERIFY) check(this.original, ctx, got);
            return got;
        }

        @Override
        public void fillArray(double[] array, ContextProvider provider) {
            provider.fillAllDirectly(array, this);
        }

        @Override
        public DensityFunction mapAll(Visitor visitor) {
            return this.original.mapAll(visitor);
        }

        @Override
        public double minValue() {
            return this.minVal;
        }

        @Override
        public double maxValue() {
            return this.maxVal;
        }

        @Override
        public KeyDispatchDataCodec<? extends DensityFunction> codec() {
            return this.original.codec();
        }

        @Override
        public boolean equals(Object o) {
            if (this == o) return true;
            return o instanceof Baked b && this.original.equals(b.original);
        }

        @Override
        public int hashCode() {
            return this.original.hashCode();
        }
    }

    public static DensityFunction unwrap(DensityFunction fn) {
        return fn instanceof Baked b ? b.original() : fn;
    }

    public static NoiseRouter unwrapRouter(NoiseRouter router) {
        return router.mapAll(DensityCompiler::unwrap);
    }

    public static net.minecraft.world.level.biome.Climate.Sampler unwrapClimate(net.minecraft.world.level.biome.Climate.Sampler s) {
        DensityFunction.Visitor v = DensityCompiler::unwrap;
        return new net.minecraft.world.level.biome.Climate.Sampler(
                s.temperature().mapAll(v), s.humidity().mapAll(v), s.continentalness().mapAll(v),
                s.erosion().mapAll(v), s.depth().mapAll(v), s.weirdness().mapAll(v), s.spawnTarget());
    }

    // Generated bytecode uses these bridges to avoid embedding SRG names.

    public static double callNormalNoise(Object noise, double x, double y, double z) {
        return ((NormalNoise) noise).getValue(x, y, z);
    }

    public static double callShared(Object shared, DensityFunction.FunctionContext ctx) {
        return ((SharedColumn) shared).compute(ctx);
    }

    public static double callFallback(Object fn, DensityFunction.FunctionContext ctx) {
        return ((DensityFunction) fn).compute(ctx);
    }

    public static double callBlend(DensityFunction.FunctionContext ctx, double v) {
        return ctx.getBlender().blendDensity(ctx, v);
    }

    public static double clamp(double v, double min, double max) {
        return Mth.clamp(v, min, max);
    }

    public static double clampedMap(double v, double fromMin, double fromMax, double toMin, double toMax) {
        return Mth.clampedMap(v, fromMin, fromMax, toMin, toMax);
    }

    public static double squeeze(double v) {
        double c = Mth.clamp(v, -1.0D, 1.0D);
        return c / 2.0D - c * c * c / 24.0D;
    }

    public static double rarity1(double v) {
        if (v < -0.5D) return 0.75D;
        if (v < 0.0D) return 1.0D;
        return v < 0.5D ? 1.5D : 2.0D;
    }

    public static double rarity2(double v) {
        if (v < -0.75D) return 0.5D;
        if (v < -0.5D) return 0.75D;
        if (v < 0.5D) return 1.0D;
        return v < 0.75D ? 2.0D : 3.0D;
    }

    public static int findSegment(Object locationsObj, float f) {
        float[] loc = (float[]) locationsObj;
        int lo = 0;
        int len = loc.length;
        while (len > 0) {
            int half = len >>> 1;
            int mid = lo + half;
            if (f < loc[mid]) {
                len = half;
            } else {
                lo = mid + 1;
                len -= half + 1;
            }
        }
        return lo - 1;
    }

    public static float splineInterp(float f, float f1, float span, float d4, float d5, float f6, float f7) {
        float t = (f - f1) / span;
        float df = f7 - f6;
        float f8 = d4 * span - df;
        float f9 = -d5 * span + df;
        return Mth.lerp(t, f6, f7) + t * (1.0F - t) * Mth.lerp(t, f8, f9);
    }

    private static void check(DensityFunction original, DensityFunction.FunctionContext ctx, double got) {
        double want = original.compute(ctx);
        boolean eq = Double.doubleToRawLongBits(got) == Double.doubleToRawLongBits(want)
                || (Double.isNaN(got) && Double.isNaN(want));
        if (eq) {
            verifyEqual.increment();
            BoostStats.verifyEqual.incrementAndGet();
        } else {
            verifyDifferent.increment();
            long d = BoostStats.verifyDifferent.incrementAndGet();
            if (d <= 8) {
                LOGGER.error("Unium verify: DensityCompiler mismatch at ({}, {}, {}): got {} vs want {} for {}",
                        ctx.blockX(), ctx.blockY(), ctx.blockZ(), got, want, original.getClass().getName());
            }
        }
    }

    public static DensityFunction compile(DensityFunction root) {
        if (!ENABLED || root == null || root instanceof Baked) return root;
        if (!worthCompiling(root)) return root;
        long t0 = System.nanoTime();
        try {
            Builder b = new Builder(root);
            DensityFunction baked = b.build();
            if (baked != null) {
                compiledRoots.increment();
                compiledHelpers.add(b.helperCount);
                compileNanos.add(System.nanoTime() - t0);
                return baked;
            }
        } catch (Throwable t) {
            compileFailures.increment();
            LOGGER.warn("Unium: DensityCompiler skipped {} ({})", root.getClass().getSimpleName(), t.toString());
        }
        return root;
    }

    private static boolean worthCompiling(DensityFunction f) {
        if (f instanceof DensityFunctions.HolderHolder h) f = h.function().value();
        if (f instanceof DensityFunctions.Constant || f instanceof SharedColumn || f instanceof DensityFunctions.Noise
                || f instanceof DensityFunctions.YClampedGradient) {
            return false;
        }
        return f instanceof DensityFunctions.Spline
                || f instanceof DensityFunctions.Ap2
                || f instanceof DensityFunctions.MulOrAdd
                || f instanceof DensityFunctions.Mapped
                || f instanceof DensityFunctions.Clamp
                || f instanceof DensityFunctions.RangeChoice
                || f instanceof DensityFunctions.ShiftedNoise
                || f instanceof DensityFunctions.WeirdScaledSampler
                || f instanceof DensityFunctions.BlendDensity;
    }

    private static DensityFunction.NoiseHolder shiftNoiseHolder(DensityFunction f) {
        try {
            Method m = shiftOffsetNoiseMethod;
            if (m == null) {
                Class<?> iface = Class.forName("net.minecraft.world.level.levelgen.DensityFunctions$ShiftNoise");
                for (Method cand : iface.getDeclaredMethods()) {
                    if (cand.getParameterCount() == 0 && cand.getReturnType() == DensityFunction.NoiseHolder.class) {
                        cand.setAccessible(true);
                        m = cand;
                        break;
                    }
                }
                if (m == null) return null;
                shiftOffsetNoiseMethod = m;
            }
            return (DensityFunction.NoiseHolder) m.invoke(f);
        } catch (Throwable t) {
            return null;
        }
    }

    private static boolean isSplineSupported(CubicSpline<?, ?> s) {
        if (s instanceof CubicSpline.Constant<?, ?>) return true;
        if (s instanceof CubicSpline.Multipoint<?, ?> m) {
            if (!(m.coordinate() instanceof DensityFunctions.Spline.Coordinate)) return false;
            for (CubicSpline<?, ?> v : m.values()) {
                if (!isSplineSupported(v)) return false;
            }
            return true;
        }
        return false;
    }

    private static final class NodeInfo {
        int refCount;
        int estBytes;
        String helper;
        boolean isSpline;
        boolean analyzed;
    }

    private static final class Builder {
        private final DensityFunction root;
        private final IdentityHashMap<Object, NodeInfo> infoMap = new IdentityHashMap<>(128);
        private final List<Object> helperOrder = new ArrayList<>();
        private final List<Object> refs = new ArrayList<>();
        private final IdentityHashMap<Object, Integer> refIndex = new IdentityHashMap<>();
        int helperCount;
        boolean hasSpline;

        Builder(DensityFunction root) {
            this.root = root;
        }

        DensityFunction build() throws Throwable {

            countRefs(this.root, 0);
            // Avoid a generated class and extra dispatch for tiny subtrees.

            if (this.infoMap.size() < 8 && !this.hasSpline) return null;

            estimateDf(this.root, true);
            if (this.helperOrder.size() > 1800) return null;

            String pkg = OWNER.substring(0, OWNER.lastIndexOf('/') + 1);
            String clsName = pkg + "UniumDf$" + CLASS_SEQ.incrementAndGet();

            ClassWriter cw = new ClassWriter(ClassWriter.COMPUTE_FRAMES) {
                @Override
                protected ClassLoader getClassLoader() {
                    return DensityCompiler.class.getClassLoader();
                }

                @Override
                protected String getCommonSuperClass(String type1, String type2) {
                    String t1 = clsName.equals(type1) ? BAKED_OWNER : type1;
                    String t2 = clsName.equals(type2) ? BAKED_OWNER : type2;
                    return super.getCommonSuperClass(t1, t2);
                }
            };
            cw.visit(V17, ACC_FINAL | ACC_SUPER, clsName, null, BAKED_OWNER, null);

            MethodVisitor ctor = cw.visitMethod(0, "<init>", CTOR_DESC, null, null);
            ctor.visitCode();
            ctor.visitVarInsn(ALOAD, 0);
            ctor.visitVarInsn(ALOAD, 1);
            ctor.visitVarInsn(ALOAD, 2);
            ctor.visitMethodInsn(INVOKESPECIAL, BAKED_OWNER, "<init>", CTOR_DESC, false);
            ctor.visitInsn(RETURN);
            ctor.visitMaxs(0, 0);
            ctor.visitEnd();

            for (Object node : this.helperOrder) {
                NodeInfo info = this.infoMap.get(node);
                if (info.isSpline) {
                    MethodVisitor mv = cw.visitMethod(ACC_PRIVATE, info.helper, SPLINE_DESC, null, null);
                    mv.visitCode();
                    Emitter em = new Emitter(mv, clsName, this);
                    em.emitSplineBody((CubicSpline<?, ?>) node);
                    mv.visitInsn(FRETURN);
                    mv.visitMaxs(0, 0);
                    mv.visitEnd();
                } else {
                    MethodVisitor mv = cw.visitMethod(ACC_PRIVATE, info.helper, EVAL_DESC, null, null);
                    mv.visitCode();
                    Emitter em = new Emitter(mv, clsName, this);
                    em.emitDfBody((DensityFunction) node);
                    mv.visitInsn(DRETURN);
                    mv.visitMaxs(0, 0);
                    mv.visitEnd();
                }
            }

            MethodVisitor eval = cw.visitMethod(ACC_PROTECTED, "eval", EVAL_DESC, null, null);
            eval.visitCode();
            Emitter em = new Emitter(eval, clsName, this);
            em.emitDfBody(this.root);
            eval.visitInsn(DRETURN);
            eval.visitMaxs(0, 0);
            eval.visitEnd();

            cw.visitEnd();
            byte[] bytes = cw.toByteArray();
            MethodHandles.Lookup hidden = LOOKUP.defineHiddenClass(bytes, true);
            MethodHandle handle = hidden.findConstructor(hidden.lookupClass(), CTOR_TYPE);
            this.helperCount = this.helperOrder.size();
            return (DensityFunction) handle.invoke(this.refs.toArray(), this.root);
        }

        int addRef(Object obj) {
            Integer existing = this.refIndex.get(obj);
            if (existing != null) return existing;
            int idx = this.refs.size();
            this.refs.add(obj);
            this.refIndex.put(obj, idx);
            return idx;
        }

        private void countRefs(DensityFunction f, int depth) {
            while (f instanceof DensityFunctions.HolderHolder h) f = h.function().value();
            NodeInfo info = this.infoMap.get(f);
            if (info != null) {
                info.refCount++;
                return;
            }
            info = new NodeInfo();
            info.refCount = 1;
            this.infoMap.put(f, info);
            if (depth > 256) return;
            if (f instanceof DensityFunctions.Ap2 a) {
                countRefs(a.argument1(), depth + 1);
                countRefs(a.argument2(), depth + 1);
            } else if (f instanceof DensityFunctions.MulOrAdd m) {
                countRefs(m.input(), depth + 1);
            } else if (f instanceof DensityFunctions.Mapped m) {
                countRefs(m.input(), depth + 1);
            } else if (f instanceof DensityFunctions.Clamp c) {
                countRefs(c.input(), depth + 1);
            } else if (f instanceof DensityFunctions.RangeChoice r) {
                countRefs(r.input(), depth + 1);
                countRefs(r.whenInRange(), depth + 1);
                countRefs(r.whenOutOfRange(), depth + 1);
            } else if (f instanceof DensityFunctions.ShiftedNoise s) {
                countRefs(s.shiftX(), depth + 1);
                countRefs(s.shiftY(), depth + 1);
                countRefs(s.shiftZ(), depth + 1);
            } else if (f instanceof DensityFunctions.WeirdScaledSampler w) {
                countRefs(w.input(), depth + 1);
            } else if (f instanceof DensityFunctions.BlendDensity b) {
                countRefs(b.input(), depth + 1);
            } else if (f instanceof DensityFunctions.Spline sp) {
                if (isSplineSupported(sp.spline())) {
                    this.hasSpline = true;
                    countSplineRefs(sp.spline(), depth + 1);
                }
            }
        }

        private void countSplineRefs(CubicSpline<?, ?> s, int depth) {
            NodeInfo info = this.infoMap.get(s);
            if (info != null) {
                info.refCount++;
                return;
            }
            info = new NodeInfo();
            info.refCount = 1;
            info.isSpline = true;
            this.infoMap.put(s, info);
            if (depth > 256) return;
            if (s instanceof CubicSpline.Multipoint<?, ?> m) {
                DensityFunctions.Spline.Coordinate c = (DensityFunctions.Spline.Coordinate) m.coordinate();
                countRefs(c.function().value(), depth + 1);
                boolean multi = m.locations().length >= 2;
                for (CubicSpline<?, ?> v : m.values()) {
                    countSplineRefs(v, depth + 1);
                    if (multi) {
                        NodeInfo child = this.infoMap.get(v);
                        if (child != null) child.refCount++; // Emitted in two adjacent segments.
                    }
                }
            }
        }

        private int estimateDf(DensityFunction f, boolean isRoot) {
            while (f instanceof DensityFunctions.HolderHolder h) f = h.function().value();
            NodeInfo info = this.infoMap.get(f);
            if (info == null) return 20;
            if (info.analyzed) return info.helper != null ? 14 : info.estBytes;
            info.analyzed = true;

            int bytes;
            if (f instanceof DensityFunctions.Constant) {
                bytes = 4;
            } else if (f instanceof DensityFunctions.YClampedGradient) {
                bytes = 28;
            } else if (f instanceof DensityFunctions.Noise) {
                bytes = 32;
            } else if (f instanceof SharedColumn) {
                bytes = 18;
            } else if (f instanceof DensityFunctions.Ap2 a) {
                bytes = estimateDf(a.argument1(), false) + estimateDf(a.argument2(), false) + 22;
            } else if (f instanceof DensityFunctions.MulOrAdd m) {
                bytes = estimateDf(m.input(), false) + 8;
            } else if (f instanceof DensityFunctions.Mapped m) {
                bytes = estimateDf(m.input(), false) + 18;
            } else if (f instanceof DensityFunctions.Clamp c) {
                bytes = estimateDf(c.input(), false) + 16;
            } else if (f instanceof DensityFunctions.RangeChoice r) {
                bytes = estimateDf(r.input(), false) + estimateDf(r.whenInRange(), false) + estimateDf(r.whenOutOfRange(), false) + 32;
            } else if (f instanceof DensityFunctions.ShiftedNoise s) {
                bytes = estimateDf(s.shiftX(), false) + estimateDf(s.shiftY(), false) + estimateDf(s.shiftZ(), false) + 40;
            } else if (f instanceof DensityFunctions.WeirdScaledSampler w) {
                bytes = estimateDf(w.input(), false) + 48;
            } else if (f instanceof DensityFunctions.BlendDensity b) {
                bytes = estimateDf(b.input(), false) + 12;
            } else if (f instanceof DensityFunctions.Spline sp) {
                bytes = isSplineSupported(sp.spline()) ? estimateSpline(sp.spline()) + 4 : 18;
            } else {
                String cn = f.getClass().getName();
                if (SHIFT_CLASS.equals(cn) || SHIFTA_CLASS.equals(cn) || SHIFTB_CLASS.equals(cn)) {
                    bytes = 36;
                } else {
                    bytes = 18;
                }
            }
            info.estBytes = bytes;
            if (!isRoot && ((info.refCount >= 2 && bytes >= 220) || bytes >= 1200)) {
                info.helper = "h" + this.helperOrder.size();
                this.helperOrder.add(f);
                return 14;
            }
            return bytes;
        }

        private int estimateSpline(CubicSpline<?, ?> s) {
            NodeInfo info = this.infoMap.get(s);
            if (info == null) return 10;
            if (info.analyzed) return info.helper != null ? 14 : info.estBytes;
            info.analyzed = true;

            int bytes;
            if (s instanceof CubicSpline.Constant<?, ?>) {
                bytes = 4;
            } else if (s instanceof CubicSpline.Multipoint<?, ?> m) {
                DensityFunctions.Spline.Coordinate c = (DensityFunctions.Spline.Coordinate) m.coordinate();
                int sum = estimateDf(c.function().value(), false) + 16;
                int n = m.locations().length;
                for (int i = 0; i < n; i++) {
                    CubicSpline<?, ?> v = m.values().get(i);
                    int child = estimateSpline(v);
                    sum += (v instanceof CubicSpline.Constant<?, ?> ? 24 : child * 2 + 24);
                }
                bytes = sum;
            } else {
                bytes = 20;
            }
            info.estBytes = bytes;
            if ((info.refCount >= 2 && bytes >= 320) || bytes >= 1200) {
                info.helper = "s" + this.helperOrder.size();
                this.helperOrder.add(s);
                return 14;
            }
            return bytes;
        }
    }

    private static final class Emitter {
        private final MethodVisitor mv;
        private final String clsName;
        private final Builder builder;
        private int nextLocal = 5; // Local slots are this, x, y, z and context in that order.

        Emitter(MethodVisitor mv, String clsName, Builder builder) {
            this.mv = mv;
            this.clsName = clsName;
            this.builder = builder;
        }

        private int allocLocal(int slots) {
            int l = this.nextLocal;
            this.nextLocal += slots;
            return l;
        }

        void emitDf(DensityFunction f) {
            while (f instanceof DensityFunctions.HolderHolder h) f = h.function().value();
            NodeInfo info = this.builder.infoMap.get(f);
            if (info != null && info.helper != null) {
                mv.visitVarInsn(ALOAD, 0);
                mv.visitVarInsn(ILOAD, 1);
                mv.visitVarInsn(ILOAD, 2);
                mv.visitVarInsn(ILOAD, 3);
                mv.visitVarInsn(ALOAD, 4);
                mv.visitMethodInsn(INVOKESPECIAL, clsName, info.helper, EVAL_DESC, false);
                return;
            }
            emitDfBody(f);
        }

        void emitDfBody(DensityFunction f) {
            while (f instanceof DensityFunctions.HolderHolder h) f = h.function().value();
            if (f instanceof DensityFunctions.Constant c) {
                pushDouble(c.value());
                return;
            }
            if (f instanceof DensityFunctions.YClampedGradient g) {
                mv.visitVarInsn(ILOAD, 2);
                mv.visitInsn(I2D);
                pushDouble(g.fromY());
                pushDouble(g.toY());
                pushDouble(g.fromValue());
                pushDouble(g.toValue());
                mv.visitMethodInsn(INVOKESTATIC, OWNER, "clampedMap", "(DDDDD)D", false);
                return;
            }
            if (f instanceof SharedColumn) {
                loadRef(f);
                mv.visitVarInsn(ALOAD, 4);
                mv.visitMethodInsn(INVOKESTATIC, OWNER, "callShared", "(Ljava/lang/Object;" + CTX_DESC + ")D", false);
                return;
            }
            if (f instanceof DensityFunctions.Noise n) {
                NormalNoise nn = n.noise().noise();
                if (nn == null) {
                    mv.visitInsn(DCONST_0);
                    return;
                }
                loadRef(nn);
                mv.visitVarInsn(ILOAD, 1);
                mv.visitInsn(I2D);
                pushDouble(n.xzScale());
                mv.visitInsn(DMUL);
                mv.visitVarInsn(ILOAD, 2);
                mv.visitInsn(I2D);
                pushDouble(n.yScale());
                mv.visitInsn(DMUL);
                mv.visitVarInsn(ILOAD, 3);
                mv.visitInsn(I2D);
                pushDouble(n.xzScale());
                mv.visitInsn(DMUL);
                mv.visitMethodInsn(INVOKESTATIC, OWNER, "callNormalNoise", "(Ljava/lang/Object;DDD)D", false);
                return;
            }
            if (f instanceof DensityFunctions.ShiftedNoise s) {
                NormalNoise nn = s.noise().noise();
                if (nn == null) {
                    mv.visitInsn(DCONST_0);
                    return;
                }
                loadRef(nn);
                mv.visitVarInsn(ILOAD, 1);
                mv.visitInsn(I2D);
                pushDouble(s.xzScale());
                mv.visitInsn(DMUL);
                emitDf(s.shiftX());
                mv.visitInsn(DADD);
                mv.visitVarInsn(ILOAD, 2);
                mv.visitInsn(I2D);
                pushDouble(s.yScale());
                mv.visitInsn(DMUL);
                emitDf(s.shiftY());
                mv.visitInsn(DADD);
                mv.visitVarInsn(ILOAD, 3);
                mv.visitInsn(I2D);
                pushDouble(s.xzScale());
                mv.visitInsn(DMUL);
                emitDf(s.shiftZ());
                mv.visitInsn(DADD);
                mv.visitMethodInsn(INVOKESTATIC, OWNER, "callNormalNoise", "(Ljava/lang/Object;DDD)D", false);
                return;
            }
            if (f instanceof DensityFunctions.MulOrAdd m) {
                emitDf(m.input());
                pushDouble(m.argument());
                mv.visitInsn(m.specificType() == DensityFunctions.MulOrAdd.Type.MUL ? DMUL : DADD);
                return;
            }
            if (f instanceof DensityFunctions.Ap2 a) {
                emitAp2(a);
                return;
            }
            if (f instanceof DensityFunctions.Mapped m) {
                emitMapped(m);
                return;
            }
            if (f instanceof DensityFunctions.Clamp c) {
                emitDf(c.input());
                pushDouble(c.minValue());
                pushDouble(c.maxValue());
                mv.visitMethodInsn(INVOKESTATIC, OWNER, "clamp", "(DDD)D", false);
                return;
            }
            if (f instanceof DensityFunctions.RangeChoice r) {
                emitDf(r.input());
                int tmp = allocLocal(2);
                mv.visitVarInsn(DSTORE, tmp);
                Label out = new Label();
                Label done = new Label();
                mv.visitVarInsn(DLOAD, tmp);
                pushDouble(r.minInclusive());
                mv.visitInsn(DCMPL);
                mv.visitJumpInsn(IFLT, out);
                mv.visitVarInsn(DLOAD, tmp);
                pushDouble(r.maxExclusive());
                mv.visitInsn(DCMPG);
                mv.visitJumpInsn(IFGE, out);
                emitDf(r.whenInRange());
                mv.visitJumpInsn(GOTO, done);
                mv.visitLabel(out);
                emitDf(r.whenOutOfRange());
                mv.visitLabel(done);
                return;
            }
            if (f instanceof DensityFunctions.WeirdScaledSampler w) {
                NormalNoise nn = w.noise().noise();
                emitDf(w.input());
                String rarityMethod = w.rarityValueMapper() == DensityFunctions.WeirdScaledSampler.RarityValueMapper.TYPE1
                        ? "rarity1" : "rarity2";
                mv.visitMethodInsn(INVOKESTATIC, OWNER, rarityMethod, "(D)D", false);
                if (nn == null) {
                    mv.visitInsn(POP2);
                    mv.visitInsn(DCONST_0);
                    return;
                }
                int d0 = allocLocal(2);
                mv.visitVarInsn(DSTORE, d0);
                mv.visitVarInsn(DLOAD, d0);
                loadRef(nn);
                mv.visitVarInsn(ILOAD, 1);
                mv.visitInsn(I2D);
                mv.visitVarInsn(DLOAD, d0);
                mv.visitInsn(DDIV);
                mv.visitVarInsn(ILOAD, 2);
                mv.visitInsn(I2D);
                mv.visitVarInsn(DLOAD, d0);
                mv.visitInsn(DDIV);
                mv.visitVarInsn(ILOAD, 3);
                mv.visitInsn(I2D);
                mv.visitVarInsn(DLOAD, d0);
                mv.visitInsn(DDIV);
                mv.visitMethodInsn(INVOKESTATIC, OWNER, "callNormalNoise", "(Ljava/lang/Object;DDD)D", false);
                mv.visitMethodInsn(INVOKESTATIC, "java/lang/Math", "abs", "(D)D", false);
                mv.visitInsn(DMUL);
                return;
            }
            if (f instanceof DensityFunctions.BlendDensity b) {
                mv.visitVarInsn(ALOAD, 4);
                emitDf(b.input());
                mv.visitMethodInsn(INVOKESTATIC, OWNER, "callBlend", "(" + CTX_DESC + "D)D", false);
                return;
            }
            if (f instanceof DensityFunctions.Spline sp && isSplineSupported(sp.spline())) {
                emitSpline(sp.spline());
                mv.visitInsn(F2D);
                return;
            }
            String cn = f.getClass().getName();
            if (SHIFT_CLASS.equals(cn) || SHIFTA_CLASS.equals(cn) || SHIFTB_CLASS.equals(cn)) {
                DensityFunction.NoiseHolder nh = shiftNoiseHolder(f);
                if (nh != null) {
                    NormalNoise nn = nh.noise();
                    if (nn == null) {
                        mv.visitInsn(DCONST_0);
                        return;
                    }
                    loadRef(nn);
                    if (SHIFT_CLASS.equals(cn)) {
                        mv.visitVarInsn(ILOAD, 1);
                        mv.visitInsn(I2D);
                        pushDouble(0.25D);
                        mv.visitInsn(DMUL);
                        mv.visitVarInsn(ILOAD, 2);
                        mv.visitInsn(I2D);
                        pushDouble(0.25D);
                        mv.visitInsn(DMUL);
                        mv.visitVarInsn(ILOAD, 3);
                        mv.visitInsn(I2D);
                        pushDouble(0.25D);
                        mv.visitInsn(DMUL);
                    } else if (SHIFTA_CLASS.equals(cn)) {
                        mv.visitVarInsn(ILOAD, 1);
                        mv.visitInsn(I2D);
                        pushDouble(0.25D);
                        mv.visitInsn(DMUL);
                        mv.visitInsn(DCONST_0);
                        mv.visitVarInsn(ILOAD, 3);
                        mv.visitInsn(I2D);
                        pushDouble(0.25D);
                        mv.visitInsn(DMUL);
                    } else {
                        mv.visitVarInsn(ILOAD, 3);
                        mv.visitInsn(I2D);
                        pushDouble(0.25D);
                        mv.visitInsn(DMUL);
                        mv.visitVarInsn(ILOAD, 1);
                        mv.visitInsn(I2D);
                        pushDouble(0.25D);
                        mv.visitInsn(DMUL);
                        mv.visitInsn(DCONST_0);
                    }
                    mv.visitMethodInsn(INVOKESTATIC, OWNER, "callNormalNoise", "(Ljava/lang/Object;DDD)D", false);
                    pushDouble(4.0D);
                    mv.visitInsn(DMUL);
                    return;
                }
            }

            loadRef(f);
            mv.visitVarInsn(ALOAD, 4);
            mv.visitMethodInsn(INVOKESTATIC, OWNER, "callFallback", "(Ljava/lang/Object;" + CTX_DESC + ")D", false);
        }

        private void emitAp2(DensityFunctions.Ap2 a) {
            switch (a.type()) {
                case ADD -> {
                    emitDf(a.argument1());
                    emitDf(a.argument2());
                    mv.visitInsn(DADD);
                }
                case MUL -> {
                    emitDf(a.argument1());
                    int d0 = allocLocal(2);
                    mv.visitVarInsn(DSTORE, d0);
                    Label zero = new Label();
                    Label done = new Label();
                    mv.visitVarInsn(DLOAD, d0);
                    mv.visitInsn(DCONST_0);
                    mv.visitInsn(DCMPL);
                    mv.visitJumpInsn(IFEQ, zero);
                    mv.visitVarInsn(DLOAD, d0);
                    emitDf(a.argument2());
                    mv.visitInsn(DMUL);
                    mv.visitJumpInsn(GOTO, done);
                    mv.visitLabel(zero);
                    mv.visitInsn(DCONST_0);
                    mv.visitLabel(done);
                }
                case MAX -> {
                    emitDf(a.argument1());
                    int d0 = allocLocal(2);
                    mv.visitVarInsn(DSTORE, d0);
                    Label done = new Label();
                    mv.visitVarInsn(DLOAD, d0);
                    mv.visitVarInsn(DLOAD, d0);
                    pushDouble(a.argument2().maxValue());
                    mv.visitInsn(DCMPL);
                    mv.visitJumpInsn(IFGT, done);
                    emitDf(a.argument2());
                    mv.visitMethodInsn(INVOKESTATIC, "java/lang/Math", "max", "(DD)D", false);
                    mv.visitLabel(done);
                }
                case MIN -> {
                    emitDf(a.argument1());
                    int d0 = allocLocal(2);
                    mv.visitVarInsn(DSTORE, d0);
                    Label done = new Label();
                    mv.visitVarInsn(DLOAD, d0);
                    mv.visitVarInsn(DLOAD, d0);
                    pushDouble(a.argument2().minValue());
                    mv.visitInsn(DCMPG);
                    mv.visitJumpInsn(IFLT, done);
                    emitDf(a.argument2());
                    mv.visitMethodInsn(INVOKESTATIC, "java/lang/Math", "min", "(DD)D", false);
                    mv.visitLabel(done);
                }
            }
        }

        private void emitMapped(DensityFunctions.Mapped m) {
            emitDf(m.input());
            switch (m.type()) {
                case ABS -> mv.visitMethodInsn(INVOKESTATIC, "java/lang/Math", "abs", "(D)D", false);
                case SQUARE -> {
                    mv.visitInsn(DUP2);
                    mv.visitInsn(DMUL);
                }
                case CUBE -> {
                    mv.visitInsn(DUP2);
                    mv.visitInsn(DUP2);
                    mv.visitInsn(DMUL);
                    mv.visitInsn(DMUL);
                }
                case HALF_NEGATIVE -> {
                    Label done = new Label();
                    mv.visitInsn(DUP2);
                    mv.visitInsn(DCONST_0);
                    mv.visitInsn(DCMPL);
                    mv.visitJumpInsn(IFGT, done);
                    pushDouble(0.5D);
                    mv.visitInsn(DMUL);
                    mv.visitLabel(done);
                }
                case QUARTER_NEGATIVE -> {
                    Label done = new Label();
                    mv.visitInsn(DUP2);
                    mv.visitInsn(DCONST_0);
                    mv.visitInsn(DCMPL);
                    mv.visitJumpInsn(IFGT, done);
                    pushDouble(0.25D);
                    mv.visitInsn(DMUL);
                    mv.visitLabel(done);
                }
                case SQUEEZE -> mv.visitMethodInsn(INVOKESTATIC, OWNER, "squeeze", "(D)D", false);
            }
        }

        void emitSpline(CubicSpline<?, ?> s) {
            NodeInfo info = this.builder.infoMap.get(s);
            if (info != null && info.helper != null) {
                mv.visitVarInsn(ALOAD, 0);
                mv.visitVarInsn(ILOAD, 1);
                mv.visitVarInsn(ILOAD, 2);
                mv.visitVarInsn(ILOAD, 3);
                mv.visitVarInsn(ALOAD, 4);
                mv.visitMethodInsn(INVOKESPECIAL, clsName, info.helper, SPLINE_DESC, false);
                return;
            }
            emitSplineBody(s);
        }

        void emitSplineBody(CubicSpline<?, ?> s) {
            if (s instanceof CubicSpline.Constant<?, ?> c) {
                pushFloat(c.value());
                return;
            }
            CubicSpline.Multipoint<?, ?> m = (CubicSpline.Multipoint<?, ?>) s;
            DensityFunctions.Spline.Coordinate coord = (DensityFunctions.Spline.Coordinate) m.coordinate();
            emitDf(coord.function().value());
            mv.visitInsn(D2F);
            int fVar = allocLocal(1);
            mv.visitVarInsn(FSTORE, fVar);

            float[] locs = m.locations();
            List<? extends CubicSpline<?, ?>> vals = m.values();
            float[] derivs = m.derivatives();
            int n = locs.length;

            if (n == 1) {
                emitLinearExtend(fVar, locs[0], vals.get(0), derivs[0]);
                return;
            }

            Label done = new Label();
            if (n <= 12) {
                emitSplineTree(fVar, locs, vals, derivs, 0, n, done);
            } else {
                loadRef(locs);
                mv.visitVarInsn(FLOAD, fVar);
                mv.visitMethodInsn(INVOKESTATIC, OWNER, "findSegment", "(Ljava/lang/Object;F)I", false);
                Label[] labels = new Label[n + 1];
                for (int i = 0; i <= n; i++) labels[i] = new Label();
                mv.visitTableSwitchInsn(-1, n - 1, labels[n], labels);
                for (int seg = -1; seg <= n - 1; seg++) {
                    mv.visitLabel(labels[seg + 1]);
                    emitSplineSegment(fVar, locs, vals, derivs, seg);
                    mv.visitJumpInsn(GOTO, done);
                }
            }
            mv.visitLabel(done);
        }

        /* FCMPG and IFGE preserve the reference search's branch choice for NaN. */
        private void emitSplineTree(int fVar, float[] locs, List<? extends CubicSpline<?, ?>> vals, float[] derivs,
                                    int lo, int hi, Label done) {
            if (lo == hi) {
                emitSplineSegment(fVar, locs, vals, derivs, lo - 1);
                mv.visitJumpInsn(GOTO, done);
                return;
            }
            int mid = (lo + hi) >>> 1;
            Label right = new Label();
            mv.visitVarInsn(FLOAD, fVar);
            pushFloat(locs[mid]);
            mv.visitInsn(FCMPG);
            mv.visitJumpInsn(IFGE, right);
            emitSplineTree(fVar, locs, vals, derivs, lo, mid, done);
            mv.visitLabel(right);
            emitSplineTree(fVar, locs, vals, derivs, mid + 1, hi, done);
        }

        private void emitSplineSegment(int fVar, float[] locs, List<? extends CubicSpline<?, ?>> vals, float[] derivs, int seg) {
            int last = locs.length - 1;
            if (seg < 0) {
                emitLinearExtend(fVar, locs[0], vals.get(0), derivs[0]);
                return;
            }
            if (seg >= last) {
                emitLinearExtend(fVar, locs[last], vals.get(last), derivs[last]);
                return;
            }
            float f1 = locs[seg];
            float span = locs[seg + 1] - f1;
            mv.visitVarInsn(FLOAD, fVar);
            pushFloat(f1);
            pushFloat(span);
            pushFloat(derivs[seg]);
            pushFloat(derivs[seg + 1]);
            emitSpline(vals.get(seg));
            emitSpline(vals.get(seg + 1));
            mv.visitMethodInsn(INVOKESTATIC, OWNER, "splineInterp", "(FFFFFFF)F", false);
        }

        private void emitLinearExtend(int fVar, float loc, CubicSpline<?, ?> val, float deriv) {
            emitSpline(val);
            if (deriv != 0.0F) {
                pushFloat(deriv);
                mv.visitVarInsn(FLOAD, fVar);
                pushFloat(loc);
                mv.visitInsn(FSUB);
                mv.visitInsn(FMUL);
                mv.visitInsn(FADD);
            }
        }

        private void loadRef(Object obj) {
            int idx = this.builder.addRef(obj);
            mv.visitVarInsn(ALOAD, 0);
            mv.visitFieldInsn(GETFIELD, BAKED_OWNER, "refs", "[Ljava/lang/Object;");
            pushInt(idx);
            mv.visitInsn(AALOAD);
        }

        private void pushInt(int v) {
            if (v >= -1 && v <= 5) mv.visitInsn(ICONST_0 + v);
            else if (v >= Byte.MIN_VALUE && v <= Byte.MAX_VALUE) mv.visitIntInsn(BIPUSH, v);
            else if (v >= Short.MIN_VALUE && v <= Short.MAX_VALUE) mv.visitIntInsn(SIPUSH, v);
            else mv.visitLdcInsn(v);
        }

        private void pushDouble(double v) {
            long bits = Double.doubleToRawLongBits(v);
            if (bits == 0L) mv.visitInsn(DCONST_0); // LDC preserves negative zero.
            else if (v == 1.0D) mv.visitInsn(DCONST_1);
            else mv.visitLdcInsn(v);
        }

        private void pushFloat(float v) {
            int bits = Float.floatToRawIntBits(v);
            if (bits == 0) mv.visitInsn(FCONST_0); // LDC preserves negative zero.
            else if (v == 1.0F) mv.visitInsn(FCONST_1);
            else if (v == 2.0F) mv.visitInsn(FCONST_2);
            else mv.visitLdcInsn(v);
        }
    }

    public static String summary() {
        if (!ENABLED) return "density compiler off";
        String base = String.format(java.util.Locale.ROOT,
                "density compiler %d roots (%d helpers, %.1f ms%s)",
                compiledRoots.sum(), compiledHelpers.sum(), compileNanos.sum() / 1e6,
                compileFailures.sum() > 0 ? ", " + compileFailures.sum() + " skipped" : "");
        if (verifyEqual.sum() + verifyDifferent.sum() > 0) {
            base += " (verify " + verifyEqual.sum() + " equal / " + verifyDifferent.sum() + " different)";
        }
        return base;
    }
}
