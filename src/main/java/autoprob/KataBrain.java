package autoprob;

import java.io.*;
import java.text.DecimalFormat;
import java.util.Hashtable;
import java.util.Map;
import java.util.Properties;

import com.google.gson.Gson;
import com.google.gson.JsonSyntaxException;

import autoprob.katastruct.KataAnalysisResult;
import autoprob.katastruct.KataQuery;

// runs katago in a thread, can handle multiple simul queries, aggregates and returns them
public class KataBrain {
	private final Process process;
	private final Properties props;
	private boolean debugPrintKatago = false;
	private BufferedReader reader;
	private Map<String, KataAnalysisResult> results = new Hashtable<>();
	private Map<String, String> errors = new Hashtable<>();
	private volatile boolean processEnded = false;
	private volatile String lastProcessOutput;
	private static final DecimalFormat df = new DecimalFormat("0.00");
	public String modelPath;
	private Thread thread;
	// a time (System.currentTimeMillis) after which no new query is taken, 0 for none. a caller
	// that gives a piece of work a time limit sets it: doQuery then throws OutOfTime, and the
	// work in hand unwinds to wherever the caller deals with it
	private volatile long deadline;

	// thrown by doQuery once the deadline is past (setDeadline)
	public static class OutOfTime extends RuntimeException {
		public OutOfTime() {
			super("out of time");
		}
	}

    /** Allows a separate engine transport to reuse the existing analyzer API. */
    protected KataBrain() {
        this.props = new Properties();
        this.process = null;
    }

	public KataBrain(Properties props) throws Exception {
		this(props, null);
	}

	public KataBrain(Properties props, String modelPathOverride) throws Exception {
		this.props = props;
		String kataPath = props.getProperty("katago").trim();
		String configPath = props.getProperty("kata.config").trim();
		System.out.println("KataGo config: " + new File(configPath).getAbsolutePath());
		modelPath = props.getProperty("kata.model").trim();
		String humanModelPath = props.getProperty("kata.human_model");
		if (modelPathOverride != null) {
			modelPath = modelPathOverride;
		}
		debugPrintKatago = Boolean.parseBoolean(props.getProperty("kata.debug_print", "false"));

		// create a native katago process
		ProcessBuilder processBuilder = new ProcessBuilder();
		processBuilder.redirectErrorStream(true);
		try {
			// pass in human model if we have it
			if (humanModelPath != null && !humanModelPath.isEmpty()) {
				processBuilder.command(kataPath, "analysis", "-config", configPath, "-model", modelPath, "-human-model", humanModelPath);
			} else {
				processBuilder.command(kataPath, "analysis", "-config", configPath, "-model", modelPath);
			}
			process = processBuilder.start();
			
			reader = new BufferedReader(new InputStreamReader(process.getInputStream()));
			
			try {
				thread = new Thread() {
					public void run() {
						System.out.println("katabrain Thread Running");
						try {
							KataBrain.this.processKataResponses();
						} catch (InterruptedIOException e) {
							System.out.println("Thread was interrupted during I/O");
							Thread.currentThread().interrupt(); // Optional: re-interrupt the thread
						} catch (Exception e) {
							e.printStackTrace();
						} finally {
							processEnded = true; // wake up any getResult waiters
							if (process != null) {
								process.destroy(); // Ensure process is terminated when done
							}
						}
					}
				};

				thread.start();
			} catch (Exception e1) {
				e1.printStackTrace();
			}
		} catch (Exception e) {
			String err = e.getLocalizedMessage();
			String message = String.format("Failed to start the engine.\n\nError: %s",
					(err == null) ? "(No message)" : err);
			System.out.println(message);
			throw e;
		}
	}

	public void stopKataBrain() {
        System.out.println("Stopping KataBrain...");
		if (thread != null) {
			thread.interrupt(); // Interrupt the thread, causing blocking I/O to throw an exception
		}
		if (process != null) {
			try {
				process.destroy(); // Attempt to terminate the process
				process.waitFor(5, java.util.concurrent.TimeUnit.SECONDS); // Wait for the process to terminate
				process.destroyForcibly(); // Force termination if not already done
			} catch (InterruptedException e) {
				System.out.println("Failed to terminate the process cleanly");
			}
		}
		if (reader != null) {
			try {
				reader.close(); // Close the reader to release any blocked I/O
			} catch (IOException e) {
				System.out.println("Failed to close the reader properly");
				e.printStackTrace();
			}
		}
	}

	protected void processKataResponses() throws Exception {
		boolean printSummary = Boolean.parseBoolean(props.getProperty("kata.print_summary_result", "false"));
		boolean printWarnings = Boolean.parseBoolean(props.getProperty("kata.print_warnings", "true"));
		Gson gson = new Gson();
		String line;
		long startTime = 0;
		int total = 0;
		boolean started = false;
		while ((line = reader.readLine()) != null) {
			if (!line.isBlank()) {
				lastProcessOutput = line.length() > 500
					? line.substring(line.length() - 500) : line;
			}
			if (line.contains("{\"error")) {
				String errorId = extractJsonStringValue(line, "id");
				if (errorId != null) {
					System.out.println("bad analysis: " + line);
					int errorJsonStart = line.indexOf("{\"error\"");
					String normalizedError = errorJsonStart >= 0 ? line.substring(errorJsonStart) : line;
					synchronized (this) {
						errors.put(errorId, normalizedError);
					}
				}
				continue;
			}
			if (line.contains("Uncaught exception")) {
				System.out.println("fatal error: " + line);
				throw new RuntimeException("fatal error: " + line);
			}
			if (line.contains("terminating with"))
				throw new RuntimeException("ending on katago error: " + line);
			
			// print to debug
			if (debugPrintKatago) {
				System.out.println("kata: " + line);
			} else if (printWarnings && line.contains("Warning:")) {
				System.out.println("kata: " + line);
			}

			if (line.startsWith("{")) {
				KataAnalysisResult kres = gson.fromJson(line, KataAnalysisResult.class);
				if (kres.id != null && kres.id.startsWith("nudge")) {
					continue; // wake-up query, result is meaningless
				}
				total++;
				double avgTime = (System.currentTimeMillis() - startTime) / (double)total;
				if (printSummary)
					System.out.println("> KBRAIN parsed: " + kres.id + ", turn: " + kres.turnNumber + ", score: " + df.format(kres.rootInfo.scoreLead) + ", avg ms: " + df.format(avgTime));

				synchronized (this) {
					// record result
					results.put(kres.id + kres.turnNumber, kres);
				}
			}
			else if (line.contains("ready to begin handling requests")) {
				System.out.println(line);
				startTime = System.currentTimeMillis();
				started = true;
			}
			else {
				if (started) {
					// print out other lines
					System.out.println(line);
				}
			}
		}
	}

	// the last thing the process printed, for the error a query gets when the process is gone
	private String lastOutput() {
		return lastProcessOutput == null ? "" : ": " + lastProcessOutput;
	}

	// false once the katago process has exited; pending queries will error out
	public boolean isAlive() {
		return !processEnded;
	}

	public void setDeadline(long deadline) {
		this.deadline = deadline;
	}

	public void doQuery(KataQuery query) throws Exception {
		long end = deadline;
		if (end > 0 && System.currentTimeMillis() > end) throw new OutOfTime();
		send(query);
	}

	// the query goes to katago whatever the deadline: the nudge has to get through
	private void send(KataQuery query) {
		Gson gson = new Gson();
		String qjson = gson.toJson(query, KataQuery.class);
		// System.out.println("KENG (" + "x" + ") moves: " + query.moves.size() + ", visits: " + query.maxVisits + ", query: " + qjson);
		
		// one query at a time on the pipe: callers on several threads each write a whole line
		synchronized (sendLock) {
			PrintWriter pw = new PrintWriter(process.getOutputStream());
			pw.println(qjson);
			pw.flush();
		}
	}

	private final Object sendLock = new Object();

	/**
	 * Waits for a KataGo result. Timeout is read from props (kata.query.timeout.ms).
	 * A value of 0 means no timeout (wait indefinitely).
	 */
	// the analysis engine can lose the wakeup for a request it has already read and
	// parsed: it then sits idle until the next request arrives, which flushes the
	// stuck one immediately. when a result is overdue we send a trivial one-visit
	// query purely to kick the scheduler.
	private void nudgeEngine() {
		try {
			KataQuery kq = new KataQuery();
			kq.id = "nudge" + Math.random();
			kq.initialStones = new java.util.ArrayList<>();
			kq.moves = new java.util.ArrayList<>();
			kq.analyzeTurns = new java.util.ArrayList<>();
			kq.analyzeTurns.add(0);
			kq.maxVisits = 1;
			System.out.println("result overdue, nudging katago scheduler");
			send(kq);
		} catch (Exception e) {
			System.out.println("nudge failed: " + e.getMessage());
		}
	}

	public KataAnalysisResult getResult(String id, int targetTurn) {
//		System.out.println("brain fetching: " + id + " : " + targetTurn);
		long timeoutMs = Long.parseLong(props.getProperty("kata.query.timeout.ms", "0"));
		long nudgeMs = Long.parseLong(props.getProperty("kata.nudge.ms", "30000"));
		String nm = id + targetTurn; // lookup
		long startTime = System.currentTimeMillis();
		long lastNudge = startTime;
		while (true) {
			// read before checking the maps: if the process ended, any result it
			// produced is already visible, so a miss below means it will never come
			boolean ended = processEnded;
			synchronized (this) {
				if (errors.containsKey(id)) {
					String errorMsg = errors.remove(id);
					KataAnalysisResult errorResult = new KataAnalysisResult();
					errorResult.id = id;
					errorResult.turnNumber = targetTurn;
					errorResult.error = errorMsg;
					return errorResult;
				}
				// getting the value removes it from our map
				if (results.containsKey(nm)) {
//					System.out.println("brain found: " + id + " : " + targetTurn);
					return results.remove(nm);
				}
			}
			if (ended) {
				System.err.println("KataGo process ended while waiting for id=" + id + ", turn=" + targetTurn);
				KataAnalysisResult errorResult = new KataAnalysisResult();
				errorResult.id = id;
				errorResult.turnNumber = targetTurn;
				errorResult.error = process != null && !process.isAlive()
					? "KataGo process exited with code " + process.exitValue() + lastOutput()
					: "katago process ended unexpectedly" + lastOutput();
				return errorResult;
			}
			if (nudgeMs > 0 && System.currentTimeMillis() - lastNudge > nudgeMs) {
				nudgeEngine();
				lastNudge = System.currentTimeMillis();
			}
			if (timeoutMs > 0 && System.currentTimeMillis() - startTime > timeoutMs) {
				System.err.println("KataGo query timed out after " + (timeoutMs / 1000) +
						"s for id=" + id + ", turn=" + targetTurn);
				KataAnalysisResult errorResult = new KataAnalysisResult();
				errorResult.id = id;
				errorResult.turnNumber = targetTurn;
				errorResult.error = "KataGo query timed out after " + (timeoutMs / 1000) + " seconds";
				return errorResult;
			}
			try {
				Thread.sleep(1);
			} catch (InterruptedException e) {
			}
		}
	}

	/** Extract a string value for a given key from a JSON-like string, e.g. "id":"abc" → abc */
	private static String extractJsonStringValue(String text, String key) {
		String search = "\"" + key + "\":\"";
		int start = text.indexOf(search);
		if (start < 0) return null;
		start += search.length();
		int end = text.indexOf("\"", start);
		if (end < 0) return null;
		return text.substring(start, end);
	}
}
