package run.hexposure.engine;

import run.hexposure.engine.IEngineListener;

interface IEngine {
    /** The listener gets the present state at once, then every change. */
    void listen(IEngineListener listener);
    /** The app left the screen. Work goes on, and the next listen() tells how it ended. */
    void unlisten(IEngineListener listener);
    /** Takes a Job as JSON and puts it at the end of the queue. */
    void add(String job);
    /** Stops a running job or takes a waiting one out of the queue. */
    void stop(String id);
    /** Gives the memory of a loaded model back. */
    void rest();
    String log();
}
