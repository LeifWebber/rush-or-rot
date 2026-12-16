package dev.rushorrot.gametest;

/** System properties used only by isolated GameTest suites. */
public final class TestProperties {
    private TestProperties() {}

    public static final String ADMIN_SPECTATOR = "ror.test.adminSpectator";
    public static final String CAMP_HONOUR = "ror.test.campHonour";
    public static final String ASSEMBLY_SEATS = "ror.test.assemblySeats";
    public static final String ALTAR_SEATS = "ror.test.altarSeats";
    public static final String CAMP_ERRANDS = "ror.test.campErrands";
    public static final String CAMP_STAND_INS = "ror.test.campStandIns";
    public static final String CAMP_STAND_IN_BODIES = "ror.test.campStandInBodies";
    public static final String CAMP_SEATS = "ror.test.campSeats";
    public static final String CAMP_HONOUR_DISPLAY = "ror.test.campHonourDisplay";
    public static final String CAMP_REPLAY = "ror.test.campReplay";
    public static final String CELEBRATION = "ror.test.celebration";
    public static final String CAMP_CEREMONY = "ror.test.campCeremony";
    public static final String COMBAT_DEPARTURE = "ror.test.combatDeparture";
    public static final String CREEPER_UNLOCK = "ror.test.creeperUnlock";
    public static final String CREDIT_BOOTHS = "ror.test.creditBooths";
    public static final String CRASH_BOUNDARY = "ror.test.crash.boundary";
    public static final String CRASH_SCENARIO = "ror.test.crash.scenario";
    /** Where the edited built-in default lobby pack is written (DefaultLobbyEditGameTest); unset, that test is inert. */
    public static final String DEFAULT_LOBBY_EDIT = "ror.test.defaultLobbyEdit";
    public static final String FULL_CHECKPOINT = "ror.test.fullCheckpoint";
    public static final String FULL_FLOW = "ror.test.fullFlow";
    public static final String FULL_FLOW_FAULT = "ror.test.fullFlowFault";
    public static final String HUMAN_ENTRY = "ror.test.humanEntry";
    public static final String IDENTITY_RUNTIME = "ror.test.identityRuntime";
    public static final String LOBBY_ADMIN = "ror.test.lobbyAdmin";
    public static final String LOBBY_ARCHIVE = "ror.test.lobbyArchive";
    /** Absolute path of a lobby pack source directory to build (scripts/lobby-pack.py). */
    public static final String LOBBY_PACK = "ror.test.lobbyPack";
    public static final String LOBBY_FOUNDATION = "ror.test.lobbyFoundation";
    public static final String LOBBY_MOVEMENT = "ror.test.lobbyMovement";
    public static final String LOBBY_RUNTIME = "ror.test.lobbyRuntime";
    public static final String PARTICIPATION_EXIT = "ror.test.participationExit";
    public static final String PERSONAL_HUNT = "ror.test.personalHunt";
    public static final String PERSONAL_HUNT_FAULT = "ror.test.personalHuntFault";
    public static final String PROFILE_CRASH_BOUNDARY = "ror.test.profileCrash.boundary";
    public static final String RECOVERY = "ror.test.recovery";
    public static final String REPLAY_COMPAT = "ror.test.replayCompat";
    /** Where {@link TestReport} writes every test's running time; scripts/gametest.py sets it for each run. */
    public static final String REPORT = "ror.test.report";
    public static final String RESTART_DIRECTORY = "ror.test.restart.directory";
    public static final String RESTART_OPERATION = "ror.test.restart.operation";
    public static final String RESTART_PHASE = "ror.test.restart.phase";
    public static final String SKELETON_ARMS = "ror.test.skeletonArms";
    public static final String STABILIZATION = "ror.test.stabilization";
    public static final String STORAGE_RESERVE = "ror.test.storageReserve";
    public static final String TEN_ROUNDS = "ror.test.tenRounds";
    public static final String TOTEM_BLESSING = "ror.test.totemBlessing";
    public static final String TOTEM_SAVE = "ror.test.totemSave";
    public static final String TOTEM_HERALD = "ror.test.totemHerald";
    public static final String TOTEM_FORTRESS_GUIDE = "ror.test.totemFortressGuide";
    public static final String WORKSHOP = "ror.test.workshop";
}
