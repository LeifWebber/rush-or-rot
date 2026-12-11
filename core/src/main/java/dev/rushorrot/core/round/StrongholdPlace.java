package dev.rushorrot.core.round;

/**
 * The stronghold a human found this round, as the block its portal room is centred on (or, lacking one, the
 * stronghold's own centre). Strongholds only generate in the overworld, so it carries no dimension: the platform
 * reads it in the round's semantic overworld. Every finder of the same stronghold records the same point.
 */
public record StrongholdPlace(int x, int y, int z) {
}
