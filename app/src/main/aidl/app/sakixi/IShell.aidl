package app.sakixi;

// Runs inside the Shizuku process with "shell" rights.
interface IShell {
    String exec(String command) = 1;
    // Direct brightness, 0..1 on the slider scale. isFinal=false: temporary, instant, no ramp.
    boolean setBrightness(float slider, boolean isFinal) = 2;
    void destroy() = 16777114; // code required by Shizuku to stop the service
}
