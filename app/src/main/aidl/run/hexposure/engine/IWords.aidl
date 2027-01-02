package run.hexposure.engine;

/** The small language model that helps with the words. Texts are UTF-8. */
interface IWords {
    /** Loads the file if it isn't loaded yet. */
    boolean open(String path);
    /** Null when it was stopped or didn't work. See native/words/words.h. */
    byte[] write(in byte[] head, in byte[] tail, int most, float warmth, int seed, float sure);
    /** What is there of the answer that is being written. */
    byte[] soFar();
    oneway void stop();
}
