package space.yuna.boost;

public final class MixinFacts {

    public static volatile String skyCellsBlockedBy;
    public static volatile String fastNoiseBlockedBy;
    public static volatile String noiseShareBlockedBy;

    public static volatile String inertWaterBlockedBy;
    /** A call to LostCitiesTodoMixin's loadedOnly redirect was found. */
    public static volatile boolean lostCitiesGuarded;

    private MixinFacts() {
    }
}
