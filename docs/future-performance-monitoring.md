> # Performance monitoring.
> 
> I'd like to have performance monitoring built in.
> - DB queries
> - screen load times
> - processing statistics
> - anything else?
> 
> I was thinking about micrometer metrics, but I'm not sure how is best to do that, given that this is the UI app, and I don't want to expose metrics outside.
> I see 2 approaches:
> 1. expose metrics in logs
> 2. save metrics into a database and make them visible/exportable in app.
> 
> But i'm open to suggestions how is the best to keep track of this even in prod.


I'd combine your two approaches: collect with Micrometer, store in a local database, and log only the slow things. Nothing needs to leave the machine. With just micrometer-core and no Actuator, this adds no HTTP endpoint.

How it fits together

Collection: timers and counters go into a small custom registry (Micrometer's StepMeterRegistry), which hands over each interval's numbers, say every minute.
Storage: a separate H2 file, so metrics never bloat or lock your library database. Old data is dropped after about 30 days.
Slow-event log: anything over a threshold goes to its own performance.log with details. Averages tell you that something is slow, and this tells you when and what.
In the app: a Diagnostics screen with the slowest operations, a comparison between app versions, and "Export" to a zip of CSV files and logs.

What to measure

Area	What	Where it hooks in
DB	Duration, count and rows per repository method	A jOOQ ExecuteListener, like your ExceptionTranslator
Screens	FXML load time, and click to content shown	FxmlLoader and named Flows
Processing	Items per second, failures, duration, queue wait	JobManager and the jobs
UI freezes	Any time the JavaFX thread is blocked for over 200 ms, with its stack trace	A small watchdog thread
Startup	Time until the window is usable	Application start
Thumbnails	Decode time, cache hit rate	ThumbnailService
AI	Time per model, and whether it runs on CUDA or fell back to CPU	ONNX sessions
Resources	Heap, GC pauses, threads	Micrometer's built-in JVM metrics

If you only build one extra thing, make it the UI freeze detector. It catches what you actually feel as slowness, including causes you didn't think to measure.

Two rules I'd follow:

No personal data: no file paths, person names or query parameter values, so an export is safe to share.
Little overhead: recording stays in memory and writing happens in the background.

For rare deep problems, Java's built-in Flight Recorder can run alongside this, so there's no need to build profiling yourself.

Decisions for you

Who reads it? If it's only you, "Export" plus a plain table of slowest operations is enough. Charts are a lot more UI work.
Always on in prod? I'd say yes, with a setting to turn it off.
Order: I'd start with collection, storage, DB timing and the freeze detector, then add the screen and the other measurements. Does that work?