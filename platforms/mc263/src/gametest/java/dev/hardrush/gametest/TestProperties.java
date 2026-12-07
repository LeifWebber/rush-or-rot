package dev.hardrush.gametest;

/** System properties used only by isolated GameTest suites. */
public final class TestProperties {
    private TestProperties() {}

    public static final String ADMIN_SPECTATOR = "hardrush.test.adminSpectator";
    public static final String CAMP_HONOUR = "hardrush.test.campHonour";
    public static final String ASSEMBLY_SEATS = "hardrush.test.assemblySeats";
    public static final String ALTAR_SEATS = "hardrush.test.altarSeats";
    public static final String CAMP_ERRANDS = "hardrush.test.campErrands";
    public static final String CAMP_SEATS = "hardrush.test.campSeats";
    public static final String CAMP_HONOUR_DISPLAY = "hardrush.test.campHonourDisplay";
    public static final String CAMP_REPLAY = "hardrush.test.campReplay";
    public static final String CELEBRATION = "hardrush.test.celebration";
    public static final String CELEBRATION_RECORD = "hardrush.test.celebrationRecord";
    public static final String CAMP_CEREMONY = "hardrush.test.campCeremony";
    public static final String COMBAT_DEPARTURE = "hardrush.test.combatDeparture";
    public static final String CREEPER_UNLOCK = "hardrush.test.creeperUnlock";
    public static final String CREDIT_BOOTHS = "hardrush.test.creditBooths";
    public static final String CRASH_BOUNDARY = "hardrush.test.crash.boundary";
    public static final String CRASH_SCENARIO = "hardrush.test.crash.scenario";
    /** Where the edited built-in default lobby pack is written (DefaultLobbyEditGameTest); unset, that test is inert. */
    public static final String DEFAULT_LOBBY_EDIT = "hardrush.test.defaultLobbyEdit";
    public static final String FULL_CHECKPOINT = "hardrush.test.fullCheckpoint";
    public static final String FULL_FLOW = "hardrush.test.fullFlow";
    public static final String FULL_FLOW_FAULT = "hardrush.test.fullFlowFault";
    public static final String HUMAN_ENTRY = "hardrush.test.humanEntry";
    public static final String IDENTITY_RUNTIME = "hardrush.test.identityRuntime";
    public static final String LOBBY_ADMIN = "hardrush.test.lobbyAdmin";
    public static final String LOBBY_ARCHIVE = "hardrush.test.lobbyArchive";
    /** Absolute path of a lobby pack source directory to build (scripts/lobby-pack.py). */
    public static final String LOBBY_PACK = "hardrush.test.lobbyPack";
    public static final String LOBBY_FOUNDATION = "hardrush.test.lobbyFoundation";
    public static final String LOBBY_MOVEMENT = "hardrush.test.lobbyMovement";
    public static final String LOBBY_RUNTIME = "hardrush.test.lobbyRuntime";
    public static final String PARTICIPATION_EXIT = "hardrush.test.participationExit";
    public static final String PERSONAL_HUNT = "hardrush.test.personalHunt";
    public static final String PERSONAL_HUNT_FAULT = "hardrush.test.personalHuntFault";
    public static final String PROFILE_CRASH_BOUNDARY = "hardrush.test.profileCrash.boundary";
    public static final String RECOVERY = "hardrush.test.recovery";
    public static final String REPLAY_COMPAT = "hardrush.test.replayCompat";
    /** Where {@link TestReport} writes every test's running time; scripts/gametest.py sets it for each run. */
    public static final String REPORT = "hardrush.test.report";
    public static final String RESTART_DIRECTORY = "hardrush.test.restart.directory";
    public static final String RESTART_OPERATION = "hardrush.test.restart.operation";
    public static final String RESTART_PHASE = "hardrush.test.restart.phase";
    public static final String STABILIZATION = "hardrush.test.stabilization";
    public static final String STORAGE_RESERVE = "hardrush.test.storageReserve";
    public static final String TEN_ROUNDS = "hardrush.test.tenRounds";
    public static final String TOTEM_BLESSING = "hardrush.test.totemBlessing";
    public static final String TOTEM_SAVE = "hardrush.test.totemSave";
    public static final String WORKSHOP = "hardrush.test.workshop";
}
