package run.hexposure.engine;

oneway interface IEngineListener {
    /** An EngineState as JSON. */
    void changed(String state);
    /** A small JPEG of the picture so far. */
    void preview(String id, in byte[] jpeg);
}
