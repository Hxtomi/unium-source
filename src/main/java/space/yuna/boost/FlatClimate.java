package space.yuna.boost;

import com.mojang.logging.LogUtils;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.SplittableRandom;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.concurrent.atomic.LongAdder;
import net.minecraft.world.level.biome.Climate;
import org.slf4j.Logger;

public final class FlatClimate {
    private static final Logger LOGGER = LogUtils.getLogger();
    public static final boolean ENABLED = !"false".equals(System.getProperty("unium.flatClimate"));
    static final boolean CHECK = Boolean.getBoolean("unium.flatClimateCheck");
    private static final int STRIDE = 13;
    private static final int STRIDE32 = 16;
    private static final int MAX_STACK = 32;
    /* A coordinate difference is at most 2^29. Seven squared differences fit below 2^61. */
    private static final long SAFE_OFFSET = 1L << 28;
    private static final AtomicInteger TREE_IDS = new AtomicInteger();

    public static final LongAdder answers = new LongAdder();
    public static final AtomicLong trees = new AtomicLong(), checked = new AtomicLong(), different = new AtomicLong();
    public static final LongAdder repeats = new LongAdder();
    private static volatile Boolean foreignOk;
    public static volatile String blockedBy;
    public static volatile String failed;
    private static final Map<Class<?>, Boolean> METRICS = new ConcurrentHashMap<>();

    private final int id;
    /* Stride 13 stores offsetSquared followed by six min and max pairs. */
    private final long[] bounds;
    /* Stride 16 holds offset, child range, padding and six min/max pairs. */
    private final int[] nodes32;
    /* An empty child range marks a leaf. */
    private final int[] childStart, childEnd;

    private final Object[] value;
    private final int root;
    private final int[] leaves;
    /* Bounds must fit [-2^28, 2^28) and depth must fit MAX_STACK. */
    private final boolean safePrune;
    /* Original nodes used to check the distance metric against this representation. */
    private final Object[] nodes;
    private static final int BEST_DISTANCE = 7;
    private volatile Class<?> goodMetric;

    /* Each thread keeps a scratch entry per tree. */
    public static final class Scratch {
        Entry[] byId = new Entry[16];
    }

    private static final class Entry {
        final FlatClimate of;
        /* Scratch layout is lastLeaf, six target coordinates and bestDistance. */
        final long[] data = {-1L, 0L, 0L, 0L, 0L, 0L, 0L, 0L};
        final int[] curStack = new int[MAX_STACK];
        final int[] endStack = new int[MAX_STACK];
        int pendingAnswers;
        int pendingRepeats;

        Entry(FlatClimate of) {
            this.of = of;
        }
    }

    public interface Carrier {
        Scratch unium$climateScratch();
    }

    private static final ThreadLocal<Scratch> LOCAL = ThreadLocal.withInitial(Scratch::new);

    private static Scratch scratch() {
        Thread t = Thread.currentThread();
        return t instanceof Carrier c ? c.unium$climateScratch() : LOCAL.get();
    }

    static void reset() {
        TREE_IDS.set(0);
    }

    private FlatClimate(Object tree) throws ReflectiveOperationException {
        Object rootNode = field(tree.getClass(), t -> t.getName().endsWith("$RTree$Node")).get(tree);
        Class<?> nodeClass = rootNode.getClass();
        while (!nodeClass.getName().endsWith("$RTree$Node")) nodeClass = nodeClass.getSuperclass();
        Field space = field(nodeClass, Climate.Parameter[].class::equals);
        Class<?> subClass = Class.forName(nodeClass.getName().replace("$Node", "$SubTree"), true, nodeClass.getClassLoader());
        Class<?> leafClass = Class.forName(nodeClass.getName().replace("$Node", "$Leaf"), true, nodeClass.getClassLoader());
        Field children = field(subClass, Class::isArray);
        Field leafValue = field(leafClass, Object.class::equals);

        // BFS storage keeps each node's children contiguous.
        List<Object> order = new ArrayList<>();
        Map<Object, Integer> index = new IdentityHashMap<>();
        order.add(rootNode);
        index.put(rootNode, 0);
        for (int n = 0; n < order.size(); n++) {
            Object node = order.get(n);
            if (!subClass.isInstance(node)) continue;
            for (Object child : (Object[]) children.get(node)) {
                if (index.putIfAbsent(child, order.size()) != null) throw new IllegalStateException("shared node");
                order.add(child);
            }
        }
        int n = order.size();
        this.bounds = new long[n * STRIDE];
        this.childStart = new int[n];
        this.childEnd = new int[n];
        this.value = new Object[n];
        this.nodes = order.toArray();
        boolean safe = true;
        int leafCount = 0;
        for (int i = 0; i < n; i++) {
            Object node = order.get(i);
            Climate.Parameter[] params = (Climate.Parameter[]) space.get(node);
            if (params.length != 7) throw new IllegalStateException("parameter space of " + params.length);
            int base = i * STRIDE;
            Climate.Parameter offset = params[6];
            long offPd = pd(offset.min(), offset.max(), 0L);
            if ((offPd >>> 29) != 0L) safe = false;
            this.bounds[base] = sq(offPd);
            for (int d = 0; d < 6; d++) {
                long mn = params[d].min();
                long mx = params[d].max();
                if ((((mn + SAFE_OFFSET) | (mx + SAFE_OFFSET)) >>> 29) != 0L) safe = false;
                this.bounds[base + 1 + d * 2] = mn;
                this.bounds[base + 2 + d * 2] = mx;
            }
            if (subClass.isInstance(node)) {
                Object[] ch = (Object[]) children.get(node);
                if (ch.length == 0) throw new IllegalStateException("empty subtree");
                int s = index.get(ch[0]);
                for (int k = 1; k < ch.length; k++) {
                    if (index.get(ch[k]) != s + k) throw new IllegalStateException("non-contiguous BFS children");
                }
                this.childStart[i] = s;
                this.childEnd[i] = s + ch.length;
            } else if (leafClass.isInstance(node)) {
                this.value[i] = leafValue.get(node);
                leafCount++;
            } else {
                throw new IllegalStateException("node " + node.getClass());
            }
        }
        this.safePrune = safe && maxDepth(0) <= MAX_STACK;
        if (this.safePrune) {
            int[] n32 = new int[n * STRIDE32];
            for (int i = 0; i < n; i++) {
                int src = i * STRIDE;
                int dst = i << 4;

                n32[dst] = (int) Math.round(Math.sqrt((double) this.bounds[src]));
                if ((long) n32[dst] * (long) n32[dst] != this.bounds[src]) {
                    // Correct sqrt rounding before using the offset as a bound.
                    long r = (long) Math.sqrt((double) this.bounds[src]);
                    while ((r + 1) * (r + 1) <= this.bounds[src]) r++;
                    while (r * r > this.bounds[src]) r--;
                    n32[dst] = (int) r;
                }
                n32[dst + 1] = this.childStart[i];
                n32[dst + 2] = this.childEnd[i];
                // Axis order is depth, continentalness, temperature, humidity, erosion and weirdness.
                n32[dst + 4] = (int) this.bounds[src + 9];
                n32[dst + 5] = (int) this.bounds[src + 10];
                n32[dst + 6] = (int) this.bounds[src + 5];
                n32[dst + 7] = (int) this.bounds[src + 6];
                n32[dst + 8] = (int) this.bounds[src + 1];
                n32[dst + 9] = (int) this.bounds[src + 2];
                n32[dst + 10] = (int) this.bounds[src + 3];
                n32[dst + 11] = (int) this.bounds[src + 4];
                n32[dst + 12] = (int) this.bounds[src + 7];
                n32[dst + 13] = (int) this.bounds[src + 8];
                n32[dst + 14] = (int) this.bounds[src + 11];
                n32[dst + 15] = (int) this.bounds[src + 12];
            }
            this.nodes32 = n32;
        } else {
            this.nodes32 = null;
        }
        this.leaves = new int[leafCount];
        int li = 0;
        for (int i = 0; i < n; i++) if (this.childStart[i] == this.childEnd[i]) this.leaves[li++] = i;
        this.root = 0;
        this.id = TREE_IDS.getAndIncrement();
    }

    private int maxDepth(int node) {
        int s = this.childStart[node], e = this.childEnd[node];
        if (s == e) return 1;
        int d = 0;
        for (int c = s; c < e; c++) {
            int cd = maxDepth(c);
            if (cd > d) d = cd;
        }
        return d + 1;
    }

    private static Field field(Class<?> c, java.util.function.Predicate<Class<?>> type) {
        Field found = null;
        for (Field f : c.getDeclaredFields()) {
            if (Modifier.isStatic(f.getModifiers()) || !type.test(f.getType())) continue;
            if (found != null) throw new IllegalStateException("two matching fields in " + c);
            found = f;
        }
        if (found == null) throw new IllegalStateException("no matching field in " + c);
        found.setAccessible(true);
        return found;
    }

    public static FlatClimate of(Object tree) {
        if (!ENABLED || !foreignMixinsOk()) return null;
        try {
            FlatClimate f = new FlatClimate(tree);
            trees.incrementAndGet();
            return f;
        } catch (Throwable t) {
            if (failed == null) {
                failed = t.toString();
                LOGGER.warn("Unium: flat climate search not built, vanilla search kept", t);
            }
            return null;
        }
    }

    public boolean accepts(Object metric) {
        Class<?> c = metric.getClass();
        if (c == this.goodMetric) return true;
        Boolean ok = METRICS.get(c);
        if (ok == null) {
            ok = testMetric(metric);
            METRICS.put(c, ok);
            if (!ok) LOGGER.info("Unium: flat climate search leaves distance metric {} to vanilla", c.getName());
        }
        if (ok) this.goodMetric = c;
        return ok;
    }

    private boolean testMetric(Object metric) {
        try {
            Class<?> type = Class.forName("net.minecraft.world.level.biome.Climate$DistanceMetric", true, Climate.class.getClassLoader());
            Method distance = null;
            for (Method m : type.getDeclaredMethods()) if (Modifier.isAbstract(m.getModifiers())) distance = m;
            if (distance == null) return false;
            distance.setAccessible(true);
            SplittableRandom random = new SplittableRandom(20261104L);
            for (int t = 0; t < 32; t++) {
                long[] p = new long[7];
                for (int d = 0; d < 6; d++) p[d] = random.nextLong(-20000L, 20000L);
                for (int s = 0; s < 64; s++) {
                    int node = random.nextInt(this.nodes.length);
                    long theirs = (Long) distance.invoke(metric, this.nodes[node], p);
                    if (theirs != dist(node, p[0], p[1], p[2], p[3], p[4], p[5])) return false;
                }
            }
            return true;
        } catch (Throwable e) {
            LOGGER.warn("Unium: flat climate search could not test a distance metric", e);
            return false;
        }
    }

    private long dist(int node, long t0, long t1, long t2, long t3, long t4, long t5) {
        int b = node * STRIDE;
        final long[] arr = this.bounds;
        long d0 = pd(arr[b + 1], arr[b + 2], t0);
        long d1 = pd(arr[b + 3], arr[b + 4], t1);
        long d2 = pd(arr[b + 5], arr[b + 6], t2);
        long d3 = pd(arr[b + 7], arr[b + 8], t3);
        long d4 = pd(arr[b + 9], arr[b + 10], t4);
        long d5 = pd(arr[b + 11], arr[b + 12], t5);
        return arr[b] + d0 * d0 + d1 * d1 + d2 * d2 + d3 * d3 + d4 * d4 + d5 * d5;
    }

    private static long pd(long min, long max, long t) {
        long a = t - max;
        long b = min - t;
        return a > 0L ? a : Math.max(b, 0L);
    }

    private static long sq(long v) {
        return v * v;
    }

    private static int pd32(int min, int max, int t) {
        int a = t - max;
        int b = min - t;
        int m = a > b ? a : b;
        return m > 0 ? m : 0;
    }

    private long dist32(int node, int t0, int t1, int t2, int t3, int t4, int t5) {
        int b = node << 4;
        final int[] n = this.nodes32;
        long off = n[b];
        long v4 = pd32(n[b + 4], n[b + 5], t4);
        long v2 = pd32(n[b + 6], n[b + 7], t2);
        long v0 = pd32(n[b + 8], n[b + 9], t0);
        long v1 = pd32(n[b + 10], n[b + 11], t1);
        long v3 = pd32(n[b + 12], n[b + 13], t3);
        long v5 = pd32(n[b + 14], n[b + 15], t5);
        return off * off + v4 * v4 + v2 * v2 + v0 * v0 + v1 * v1 + v3 * v3 + v5 * v5;
    }

    /* Preserve vanilla's DFS visitation and tie order. */
    private int searchPruned(int leaf, long best, Entry e, int t0, int t1, int t2, int t3, int t4, int t5) {
        final int[] n = this.nodes32;
        final int[] curStack = e.curStack;
        final int[] endStack = e.endStack;
        int sp = 0;
        int cur = n[1], end = n[2];
        outer:
        while (true) {
            while (cur < end) {
                int child = cur++;
                int b = child << 4;
                long off = n[b];
                long d = off * off;
                if (d >= best) continue;
                long v4 = pd32(n[b + 4], n[b + 5], t4);
                long v2 = pd32(n[b + 6], n[b + 7], t2);
                d += v4 * v4 + v2 * v2;
                if (d >= best) continue;
                long v0 = pd32(n[b + 8], n[b + 9], t0);
                long v1 = pd32(n[b + 10], n[b + 11], t1);
                d += v0 * v0 + v1 * v1;
                if (d >= best) continue;
                long v3 = pd32(n[b + 12], n[b + 13], t3);
                long v5 = pd32(n[b + 14], n[b + 15], t5);
                d += v3 * v3 + v5 * v5;
                if (d >= best) continue;
                int cs = n[b + 1], ce = n[b + 2];
                if (cs == ce) {
                    leaf = child;
                    best = d;
                    if (best == 0L) break outer;
                } else {
                    if (cur < end) {
                        curStack[sp] = cur;
                        endStack[sp] = end;
                        sp++;
                    }
                    cur = cs;
                    end = ce;
                }
            }
            if (sp == 0) break;
            sp--;
            cur = curStack[sp];
            end = endStack[sp];
        }
        return leaf;
    }

    private int searchExact(int node, int leaf, long[] scratch, long t0, long t1, long t2, long t3, long t4, long t5) {
        long best = scratch[BEST_DISTANCE];
        int start = this.childStart[node], end = this.childEnd[node];
        for (int child = start; child < end; child++) {
            long distance = dist(child, t0, t1, t2, t3, t4, t5);
            if (distance >= best) continue;
            if (this.childStart[child] == this.childEnd[child]) {
                leaf = child;
                best = distance;
                scratch[BEST_DISTANCE] = best;
            } else {
                leaf = searchExact(child, leaf, scratch, t0, t1, t2, t3, t4, t5);
                best = scratch[BEST_DISTANCE];
            }
            if (best == 0L) break;
        }
        return leaf;
    }

    private Entry entry() {
        Scratch s = scratch();
        Entry[] arr = s.byId;
        int idx = this.id;
        if (idx >= arr.length) s.byId = arr = Arrays.copyOf(arr, Math.max(idx + 1, arr.length * 2));
        Entry e = arr[idx];
        if (e == null || e.of != this) arr[idx] = e = new Entry(this);
        return e;
    }

    public Object find(Climate.TargetPoint p) {
        long t0 = p.temperature(), t1 = p.humidity(), t2 = p.continentalness(), t3 = p.erosion(), t4 = p.depth(), t5 = p.weirdness();
        Entry e = entry();
        long[] l = e.data;
        int seed = (int) l[0];
        if (++e.pendingAnswers == 256) {
            answers.add(256L);
            e.pendingAnswers = 0;
        }
        if (seed >= 0 && ClimateMemo.enabled && l[1] == t0 && l[2] == t1 && l[3] == t2 && l[4] == t3 && l[5] == t4 && l[6] == t5) {
            if (++e.pendingRepeats == 256) {
                repeats.add(256L);
                e.pendingRepeats = 0;
            }
            return this.value[seed];
        }
        boolean use32 = this.safePrune && (((t0 + SAFE_OFFSET) | (t1 + SAFE_OFFSET) | (t2 + SAFE_OFFSET)
                | (t3 + SAFE_OFFSET) | (t4 + SAFE_OFFSET) | (t5 + SAFE_OFFSET)) >>> 29) == 0L;
        long seedDist = seed < 0 ? Long.MAX_VALUE
                : (use32 ? dist32(seed, (int) t0, (int) t1, (int) t2, (int) t3, (int) t4, (int) t5) : dist(seed, t0, t1, t2, t3, t4, t5));
        int leaf;
        if (this.childStart[this.root] == this.childEnd[this.root]) {
            leaf = this.root;
        } else if (seedDist == 0L) {
            leaf = seed;
        } else if (use32) {
            leaf = searchPruned(seed, seedDist, e, (int) t0, (int) t1, (int) t2, (int) t3, (int) t4, (int) t5);
        } else {
            l[BEST_DISTANCE] = seedDist;
            leaf = searchExact(this.root, seed, l, t0, t1, t2, t3, t4, t5);
        }
        l[0] = leaf;
        l[1] = t0;
        l[2] = t1;
        l[3] = t2;
        l[4] = t3;
        l[5] = t4;
        l[6] = t5;
        if (CHECK) {
            long got = dist(leaf, t0, t1, t2, t3, t4, t5), best = Long.MAX_VALUE;
            for (int x : this.leaves) best = Math.min(best, dist(x, t0, t1, t2, t3, t4, t5));
            checked.incrementAndGet();
            if (got != best && different.incrementAndGet() <= 5) {
                LOGGER.warn("Unium flat climate check: distance {} vs nearest {}", got, best);
            }
        }
        return this.value[leaf];
    }

    public static String summary() {
        if (!ENABLED) return "flat climate search off";
        if (blockedBy != null) return "flat climate search off (" + blockedBy + ")";
        return "flat climate search " + answers.sum() + " answers in " + trees.get() + " trees"
                + (CHECK ? " (checked " + checked.get() + ", different " + different.get() + ")" : "") + (failed != null ? " (build failed once: " + failed + ")" : "");
    }

    private static boolean foreignMixinsOk() {
        Boolean ok = foreignOk;
        if (ok != null) return ok;
        synchronized (FlatClimate.class) {
            if (foreignOk != null) return foreignOk;
            String by = null;
            try {
                for (String target : new String[] {"net/minecraft/world/level/biome/Climate$ParameterList", "net/minecraft/world/level/biome/Climate$RTree",
                        "net/minecraft/world/level/biome/Climate$RTree$SubTree", "net/minecraft/world/level/biome/Climate$RTree$Node",
                        "net/minecraft/world/level/biome/Climate$RTree$Leaf", "net/minecraft/world/level/biome/Climate$Parameter"}) {
                    org.spongepowered.asm.mixin.transformer.ClassInfo info = org.spongepowered.asm.mixin.transformer.ClassInfo.fromCache(target);
                    if (info == null) continue;
                    for (org.spongepowered.asm.mixin.extensibility.IMixinInfo mixin : info.getAppliedMixins()) {
                        String name = mixin.getClassName();
                        if (name.startsWith("space.yuna.boost.") || name.startsWith("com.moepus.byepregen.") || name.startsWith("terrablender.")) continue;
                        org.spongepowered.asm.mixin.transformer.ClassInfo mi = org.spongepowered.asm.mixin.transformer.ClassInfo.forName(name.replace('.', '/'));
                        if (mi != null && mi.isInterface()) continue;
                        by = name;
                        break;
                    }
                    if (by != null) break;
                }
            } catch (Throwable t) {
                by = "mixin info unavailable";
            }
            blockedBy = by;
            if (by != null) LOGGER.info("Unium: flat climate search off, {} changes climate search", by);
            foreignOk = by == null;
            return foreignOk;
        }
    }
}
