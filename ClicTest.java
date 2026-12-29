import java.net.URI;
import java.net.URLEncoder;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/**
 * ClicTest runner for GitHub / Gitea Actions.
 * With a plan id it starts that ClicTest CI plan and waits for it (runPlan). Without one, the older way:
 * Same REST flow as ClictestCIPublisher: /getuser, then /execute + /executionStatus per suite x browser.
 * Run with the JDK source launcher (java ClicTest.java), so no build step or dependencies.
 */
// ponytail: trigger/poll logic mirrors ClictestCIPublisher in the ClicTest Jenkins plugin;
// extract a shared core module if the two drift.
public class ClicTest {

	/** Only for the older way. A plan has no default: its API key must not go to another client's ClicTest. */
	static final String OLD_SERVICE_URL = "https://preprod.clictest.com:8443/ClicTestJenkinsService/rest/jenkinsServices";
	static final HttpClient HTTP = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(30)).build();

	public static void main(String[] args) throws Exception {
		if (args.length > 0 && "--self-test".equals(args[0])) {
			selfTest();
			return;
		}

		String planId = env("CLICTEST_PLAN_ID", "");
		if (!planId.isEmpty()) {
			System.exit(runPlan(planService(env("CLICTEST_SERVICE_URL", "")), planId, env("CLICTEST_API_KEY", ""),
					env("CLICTEST_ON_FAILURE", "").toLowerCase(), Long.parseLong(env("CLICTEST_POLL_INTERVAL_SECONDS", "10")) * 1000L,
					Long.parseLong(env("CLICTEST_TIMEOUT_MINUTES", "330")) * 60_000L, 5 * 60_000L));
		}
		if (env("CLICTEST_TEST_SUITES", "").isEmpty()) {
			System.exit(planFailed("Set plan-id and api-key to run a ClicTest CI plan."));
		}
		String serviceUrl = env("CLICTEST_SERVICE_URL", OLD_SERVICE_URL);
		String envName = required("CLICTEST_ENV_NAME");
		String projectName = required("CLICTEST_PROJECT_NAME");
		String userName = required("CLICTEST_USERNAME");
		String password = dispatchPassword(env("CLICTEST_PASSWORD", ""));
		if (password.isEmpty()) {
			System.err.println("::error::Missing required input CLICTEST_PASSWORD");
			System.exit(1);
		}
		List<Object> suites = asList(parseJson(required("CLICTEST_TEST_SUITES")));
		String jobName = env("CLICTEST_JOB_NAME", env("GITHUB_REPOSITORY", "github-actions"));
		String buildNumber = env("GITHUB_RUN_NUMBER", "0");
		String clientIp = env("CLICTEST_CLIENT_IP", "");
		long pollMillis = Long.parseLong(env("CLICTEST_POLL_INTERVAL_SECONDS", "10")) * 1000L;
		long timeoutMillis = Long.parseLong(env("CLICTEST_TIMEOUT_MINUTES", "60")) * 60_000L;
		int maxParallel = Integer.parseInt(env("CLICTEST_MAX_PARALLEL", "10"));

		Map<String, String> userParams = new LinkedHashMap<>();
		userParams.put("userName", userName);
		userParams.put("password", password);
		userParams.put("envName", envName);
		HttpResponse<String> userResp = get(buildUrl(serviceUrl + "/getuser", userParams));
		String userId = userResp.body() == null ? "" : userResp.body().trim();
		if (userResp.statusCode() != 200 || userId.isEmpty()) {
			System.err.println("::error::ClicTest authentication failed (HTTP " + userResp.statusCode() + ")");
			System.exit(1);
		}

		List<Map<String, String>> tasks = new ArrayList<>();
		for (Object s : suites) {
			Map<String, Object> suite = asMap(s);
			for (Object browser : asList(suite.get("browsers"))) {
				Map<String, String> p = new LinkedHashMap<>();
				p.put("envName", envName);
				p.put("projectName", projectName);
				p.put("userId", userId);
				p.put("jobName", jobName);
				p.put("buildNumber", buildNumber);
				p.put("testSuiteName", str(suite.get("testSuiteName")));
				p.put("version", str(suite.get("testSuiteVersion")));
				p.put("url", str(suite.get("url")));
				p.put("platform", str(suite.get("platform")));
				p.put("browser", str(browser));
				p.put("clientIp", clientIp);
				tasks.add(p);
			}
		}
		if (tasks.isEmpty()) {
			System.err.println("::error::No test suite / browser combinations configured in test-suites.");
			System.exit(1);
		}

		System.out.println("ClicTest: job=" + jobName + " build=" + buildNumber + " executions=" + tasks.size());
		ExecutorService pool = Executors.newFixedThreadPool(Math.min(tasks.size(), maxParallel));
		List<Future<Result>> futures = new ArrayList<>();
		for (Map<String, String> task : tasks) {
			futures.add(pool.submit(() -> executeAndPoll(serviceUrl, task, pollMillis, timeoutMillis)));
		}
		List<Result> results = new ArrayList<>();
		for (Future<Result> f : futures) {
			results.add(f.get());
		}
		pool.shutdownNow();

		boolean failed = results.stream().anyMatch(r -> !r.success);
		report(results, failed);
		System.exit(failed ? 1 : 0);
	}

	static Result executeAndPoll(String serviceUrl, Map<String, String> task, long pollMillis, long timeoutMillis) {
		String label = task.get("testSuiteName") + " / " + task.get("platform") + " / " + task.get("browser");
		try {
			System.out.println("[ClicTest] Triggering " + label);
			HttpResponse<String> exec = get(buildUrl(serviceUrl + "/execute", task));
			if (exec.statusCode() < 200 || exec.statusCode() >= 300) {
				return new Result(label, false, null, "TRIGGER_FAILED", null, null, "HTTP " + exec.statusCode());
			}
			String executionId = str(asMap(parseJson(exec.body())).get("executionId"));
			System.out.println("[ClicTest] " + label + " executionId=" + executionId);

			long start = System.currentTimeMillis();
			while (System.currentTimeMillis() - start <= timeoutMillis) {
				Thread.sleep(pollMillis);
				HttpResponse<String> st = get(serviceUrl + "/executionStatus?executionId="
						+ URLEncoder.encode(executionId, StandardCharsets.UTF_8));
				if (st.statusCode() < 200 || st.statusCode() >= 300) {
					return new Result(label, false, executionId, "STATUS_API_FAILED", null, null, "HTTP " + st.statusCode());
				}
				Map<String, Object> json = asMap(parseJson(st.body()));
				String status = json.get("status") == null ? "UNKNOWN" : str(json.get("status"));
				System.out.println("[ClicTest] " + label + " status=" + status);
				if ("COMPLETED".equalsIgnoreCase(status)) {
					return new Result(label, true, executionId, status, str(json.get("htmlReportUrl")),
							str(json.get("pdfReportUrl")), null);
				}
				if ("FAILED".equalsIgnoreCase(status) || "TERMINATED".equalsIgnoreCase(status)) {
					return new Result(label, false, executionId, status, str(json.get("htmlReportUrl")),
							str(json.get("pdfReportUrl")), "Remote execution ended with status " + status);
				}
			}
			return new Result(label, false, executionId, "TIMEOUT", null, null, "Execution timeout reached.");
		} catch (Exception e) {
			System.err.println("[ClicTest] " + label + " failed: " + e);
			return new Result(label, false, null, "ERROR", null, null, e.toString());
		}
	}

	static void report(List<Result> results, boolean failed) throws Exception {
		StringBuilder md = new StringBuilder("## ClicTest Execution Summary\n\n")
				.append("| Test suite / platform / browser | Status | Execution ID | Report |\n|---|---|---|---|\n");
		String html = "", pdf = "";
		for (Result r : results) {
			System.out.println((r.success ? "PASS " : "FAIL ") + r.label + " status=" + r.status
					+ (r.error == null ? "" : " error=" + r.error));
			String links = (r.html.isEmpty() ? "" : "[HTML](" + r.html + ")")
					+ (r.pdf.isEmpty() ? "" : " [PDF](" + r.pdf + ")");
			md.append("| ").append(r.label).append(" | ").append(r.success ? "✅ " : "❌ ").append(r.status)
					.append(" | ").append(r.executionId).append(" | ").append(links).append(" |\n");
			if (html.isEmpty()) html = r.html;
			if (pdf.isEmpty()) pdf = r.pdf;
		}
		append("GITHUB_STEP_SUMMARY", md.toString());
		append("GITHUB_OUTPUT", "result=" + (failed ? "failure" : "success") + "\nhtml-report-url=" + html
				+ "\npdf-report-url=" + pdf + "\n");
	}

	static final class Result {
		final String label, executionId, status, html, pdf, error;
		final boolean success;

		Result(String label, boolean success, String executionId, String status, String html, String pdf, String error) {
			this.label = label;
			this.success = success;
			this.executionId = executionId == null ? "" : executionId;
			this.status = status;
			this.html = html == null ? "" : html;
			this.pdf = pdf == null ? "" : pdf;
			this.error = error;
		}
	}

	// ---- CI plan runs: ClicTest holds the suites, browsers and options; this starts the plan once and waits ----

	/** Errors ClicTest answers for good, such as a revoked key; asking again would not help. */
	static final class PlanError extends Exception {
		PlanError(String message) {
			super(message);
		}
	}

	/** Returns the exit code. onFailure: "" keeps the plan's own setting, "fail" and "warn" override it. */
	/** Takes the full address, or only https://server:port. Empty when it is not a web address. */
	static String planService(String url) {
		url = url.replaceAll("/+$", "");
		if (!url.matches("(?i)https?://[^/\\s]+(/\\S*)?")) return "";
		return url.matches("(?i)https?://[^/]+") ? url + "/ClicTestCICIDServices/rest" : url;
	}

	static int runPlan(String serviceUrl, String planId, String apiKey, String onFailure, long pollMillis,
			long timeoutMillis, long outageMillis) throws Exception {
		if (!planId.matches("\\d+")) return planFailed("plan-id must be the number shown in ClicTest, for example 101.");
		if (serviceUrl.isEmpty()) {
			return planFailed("service-url is missing or is not a web address. Copy it from the plan's GitHub Setup tab in ClicTest.");
		}
		if (apiKey.isEmpty()) return planFailed("api-key is missing. Add it as a repository secret and pass it with api-key.");
		if (!onFailure.matches("|fail|warn")) return planFailed("on-failure must be fail or warn.");
		System.out.println("::add-mask::" + apiKey);

		Map<String, Object> run;
		String runUrl;
		Thread stop;
		try {
			run = planCall(serviceUrl + "/ci/plans/" + planId + "/runs", apiKey, planRequest(), outageMillis, pollMillis);
			runUrl = serviceUrl + "/ci/runs/" + str(run.get("runId"));
			// the job was cancelled: do not leave the browsers running
			stop = new Thread(() -> cancelPlan(runUrl, apiKey));
			Runtime.getRuntime().addShutdownHook(stop);
			System.out.println("[ClicTest] " + str(run.get("planName")) + " (plan " + planId + ", revision "
					+ str(run.get("revision")) + ") run " + str(run.get("runId")));

			Map<String, String> shown = new LinkedHashMap<>();
			long end = System.currentTimeMillis() + timeoutMillis;
			while (true) {
				List<Object> items = asList(run.get("items"));
				for (int i = 0; i < items.size(); i++) {
					Map<String, Object> item = asMap(items.get(i));
					String status = str(item.get("status"));
					if (!status.equals(shown.put(String.valueOf(i), status))) {
						System.out.println("[ClicTest] " + planLabel(item) + " " + status
								+ (str(item.get("message")).isEmpty() ? "" : ": " + str(item.get("message"))));
					}
				}
				String status = str(run.get("status"));
				if (!status.equals("QUEUED") && !status.equals("RUNNING")) break;
				if (System.currentTimeMillis() > end) {
					cancelPlan(runUrl, apiKey);
					Runtime.getRuntime().removeShutdownHook(stop);
					planReport(run, true);
					return planFailed("The plan did not finish within timeout-minutes, so it was stopped.");
				}
				Thread.sleep(pollMillis);
				run = planCall(runUrl, apiKey, null, outageMillis, pollMillis);
			}
			Runtime.getRuntime().removeShutdownHook(stop);
		} catch (PlanError e) {
			return planFailed(e.getMessage());
		}

		boolean failed = !"PASSED".equals(run.get("status"));
		planReport(run, failed);
		if (!failed) return 0;
		String message = "ClicTest plan " + planId + " " + str(run.get("status"))
				+ (str(run.get("message")).isEmpty() ? "" : ": " + str(run.get("message")));
		boolean warn = onFailure.isEmpty() ? Boolean.FALSE.equals(run.get("failBuild")) : onFailure.equals("warn");
		System.out.println((warn ? "::warning::" : "::error::") + escape(message));
		return warn ? 0 : 1;
	}

	static int planFailed(String message) throws Exception {
		System.out.println("::error::" + escape(message));
		append("GITHUB_OUTPUT", "result=failure\n");
		return 1;
	}

	/** POST when body is set. Keeps trying through short outages, such as a ClicTest restart, for outageMillis. */
	static Map<String, Object> planCall(String url, String apiKey, String body, long outageMillis, long pauseMillis)
			throws Exception {
		long end = System.currentTimeMillis() + outageMillis;
		while (true) {
			String problem;
			try {
				HttpResponse<String> response = planSend(url, apiKey, body, Duration.ofMinutes(1));
				Map<String, Object> json = null;
				try {
					json = asMap(parseJson(response.body()));
				} catch (RuntimeException e) {
					// not an answer from the ClicTest service: a proxy or Tomcat error page
				}
				if (response.statusCode() == 200 && json != null) return json;
				problem = "HTTP " + response.statusCode()
						+ (json == null ? " without a ClicTest answer" : ": " + str(json.get("error")));
				if (json != null && response.statusCode() < 500) throw new PlanError(str(json.get("error")));
			} catch (java.io.IOException e) {
				problem = e.toString();
			}
			if (System.currentTimeMillis() > end) {
				throw new PlanError("ClicTest could not be used at " + url + " (" + problem
						+ "). Check service-url, and that the ClicTest service supports CI plans.");
			}
			System.out.println("[ClicTest] " + problem + "; trying again");
			Thread.sleep(pauseMillis);
		}
	}

	static HttpResponse<String> planSend(String url, String apiKey, String body, Duration timeout) throws Exception {
		HttpRequest.Builder request = HttpRequest.newBuilder(URI.create(url)).timeout(timeout)
				.header("Accept", "application/json").header("Authorization", "Bearer " + apiKey);
		if (body != null) {
			request.header("Content-Type", "application/json")
					.POST(HttpRequest.BodyPublishers.ofString(body, StandardCharsets.UTF_8));
		}
		return HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString(StandardCharsets.UTF_8));
	}

	static void cancelPlan(String runUrl, String apiKey) {
		try {
			planSend(runUrl + "/cancel", apiKey, "", Duration.ofSeconds(20));
			System.out.println("[ClicTest] Plan run stopped.");
		} catch (Exception e) {
			System.out.println("[ClicTest] The plan run could not be stopped: " + e);
		}
	}

	/** requestId is new for each step but the same for each try, so a repeated start does not run the plan twice. */
	static String planRequest() {
		String event = "";
		try {
			event = Files.readString(Path.of(env("GITHUB_EVENT_PATH", "")));
		} catch (Exception e) {
			// no event file: the variables below are enough
		}
		String[] pull = pullRequest(event);
		// Gitea's run page goes by run number, GitHub's by run id
		String runId = env(env("GITEA_ACTIONS", "").isEmpty() ? "GITHUB_RUN_ID" : "GITHUB_RUN_NUMBER", "");
		String repository = env("GITHUB_REPOSITORY", "");
		String[][] fields = { { "requestId", java.util.UUID.randomUUID().toString() },
				{ "trigger", env("GITHUB_EVENT_NAME", "") }, { "repository", repository },
				{ "branch", env("GITHUB_HEAD_REF", env("GITHUB_REF_NAME", "")) },
				{ "commit", pull[1].isEmpty() ? env("GITHUB_SHA", "") : pull[1] }, { "pullRequest", pull[0] },
				{ "runNumber", env("GITHUB_RUN_NUMBER", "") },
				{ "runUrl", runId.isEmpty() ? "" : env("GITHUB_SERVER_URL", "") + "/" + repository + "/actions/runs/" + runId } };
		StringBuilder json = new StringBuilder("{");
		for (String[] field : fields) {
			json.append(json.length() == 1 ? "" : ",").append(quote(field[0])).append(':').append(quote(field[1]));
		}
		return json.append('}').toString();
	}

	/** Number and head commit; GITHUB_SHA is a temporary merge commit on pull requests. */
	static String[] pullRequest(String eventJson) {
		try {
			Map<String, Object> pull = asMap(asMap(parseJson(eventJson)).get("pull_request"));
			return new String[] { str(pull.get("number")), str(asMap(pull.get("head")).get("sha")) };
		} catch (RuntimeException e) {
			return new String[] { "", "" };
		}
	}

	static String planLabel(Map<String, Object> item) {
		return str(item.get("suite")) + " " + str(item.get("version")) + " / " + str(item.get("platform")) + " / "
				+ str(item.get("browser")) + " " + str(item.get("browserVersion"));
	}

	static void planReport(Map<String, Object> run, boolean failed) throws Exception {
		StringBuilder md = new StringBuilder("## ClicTest: ").append(cell(run.get("planName"))).append("\n\nPlan ")
				.append(str(run.get("planId"))).append(", revision ").append(str(run.get("revision"))).append(", run ")
				.append(str(run.get("runId"))).append(": **").append(str(run.get("status"))).append("**\n\n")
				.append("| Test suite / platform / browser | Result | Details | Report |\n|---|---|---|---|\n");
		String html = "", pdf = "";
		for (Object o : asList(run.get("items"))) {
			Map<String, Object> item = asMap(o);
			String itemHtml = str(item.get("htmlReport")), itemPdf = str(item.get("pdfReport"));
			boolean passed = "PASSED".equals(item.get("status"));
			md.append("| ").append(cell(planLabel(item))).append(" | ").append(passed ? "✅ " : "❌ ")
					.append(str(item.get("status"))).append(" | ").append(cell(item.get("message"))).append(" | ")
					.append(itemHtml.isEmpty() ? "" : "[HTML](" + itemHtml + ") [PDF](" + itemPdf + ")").append(" |\n");
			if (!itemHtml.isEmpty()) System.out.println("[ClicTest] Report of " + planLabel(item) + ": " + itemHtml);
			// the outputs hold one link: the first failed execution, else the first one
			if (!itemHtml.isEmpty() && (html.isEmpty() || (!passed && !html.startsWith("!")))) {
				html = (passed ? "" : "!") + itemHtml;
				pdf = itemPdf;
			}
		}
		append("GITHUB_STEP_SUMMARY", md.toString());
		append("GITHUB_OUTPUT", "result=" + (failed ? "failure" : "success") + "\nrun-id=" + str(run.get("runId"))
				+ "\nhtml-report-url=" + (html.startsWith("!") ? html.substring(1) : html) + "\npdf-report-url=" + pdf + "\n");
	}

	/** Text for one Markdown table cell. */
	static String cell(Object text) {
		return str(text).replace("&", "&amp;").replace("<", "&lt;").replace("|", "\\|").replaceAll("\\s+", " ").trim();
	}

	/** Text for a ::error:: or ::warning:: line. */
	static String escape(String text) {
		return text.replace("%", "%25").replace("\r", "%0D").replace("\n", "%0A");
	}

	static String quote(String text) {
		StringBuilder sb = new StringBuilder("\"");
		for (char c : text.toCharArray()) {
			if (c == '"' || c == '\\') sb.append('\\').append(c);
			else if (c < 0x20) sb.append(String.format("\\u%04x", (int) c));
			else sb.append(c);
		}
		return sb.append('"').toString();
	}

	// ---- HTTP / env helpers ----

	static HttpResponse<String> get(String url) throws Exception {
		HttpRequest req = HttpRequest.newBuilder(URI.create(url)).header("Accept", "application/json")
				.timeout(Duration.ofMinutes(2)).GET().build();
		return HTTP.send(req, HttpResponse.BodyHandlers.ofString());
	}

	static String buildUrl(String base, Map<String, String> params) {
		StringBuilder sb = new StringBuilder(base).append('?');
		for (Map.Entry<String, String> e : params.entrySet()) {
			if (sb.charAt(sb.length() - 1) != '?') sb.append('&');
			sb.append(URLEncoder.encode(e.getKey(), StandardCharsets.UTF_8)).append('=')
					.append(URLEncoder.encode(e.getValue() == null ? "" : e.getValue(), StandardCharsets.UTF_8));
		}
		return sb.toString();
	}

	static String env(String name, String fallback) {
		String v = System.getenv(name);
		return v == null || v.isBlank() ? fallback : v.trim();
	}

	static String required(String name) {
		String v = env(name, null);
		if (v == null) {
			System.err.println("::error::Missing required input " + name);
			System.exit(1);
		}
		return v;
	}

	/**
	 * The configurator's Run now sends the password as the workflow_dispatch input "password".
	 * It is read from the event file and masked here, because passing ${{ inputs.password }} through
	 * "with:" would print it in the step log before any mask applies. Falls back to the password input.
	 */
	static String dispatchPassword(String fallback) {
		String path = System.getenv("GITHUB_EVENT_PATH");
		if (path == null || path.isBlank() || !Files.isRegularFile(Path.of(path))) return fallback;
		String p;
		try {
			p = eventInput(Files.readString(Path.of(path)), "password");
		} catch (Exception e) {
			System.out.println("::warning::Could not read the workflow event file; using the password input.");
			return fallback;
		}
		if (p.isEmpty()) return fallback;
		System.out.println("::add-mask::" + p);
		return p;
	}

	static String eventInput(String eventJson, String name) {
		Object inputs = asMap(parseJson(eventJson)).get("inputs");
		return inputs instanceof Map ? str(asMap(inputs).get(name)) : "";
	}

	static void append(String envFile, String text) throws Exception {
		String path = System.getenv(envFile);
		if (path != null && !path.isBlank()) {
			Files.writeString(Path.of(path), text, StandardOpenOption.CREATE, StandardOpenOption.APPEND);
		}
	}

	static String str(Object o) {
		return o == null ? "" : String.valueOf(o);
	}

	@SuppressWarnings("unchecked")
	static Map<String, Object> asMap(Object o) {
		if (!(o instanceof Map)) throw new IllegalArgumentException("Expected JSON object but got: " + o);
		return (Map<String, Object>) o;
	}

	@SuppressWarnings("unchecked")
	static List<Object> asList(Object o) {
		if (o == null) return new ArrayList<>();
		if (!(o instanceof List)) throw new IllegalArgumentException("Expected JSON array but got: " + o);
		return (List<Object>) o;
	}

	// ---- Minimal JSON parser (objects, arrays, strings, numbers, true/false/null) ----
	// ponytail: hand-rolled to keep the action dependency-free; swap for org.json if inputs get richer.

	static Object parseJson(String s) {
		int[] pos = { 0 };
		Object v = readValue(s, pos);
		skipWs(s, pos);
		if (pos[0] != s.length()) throw new IllegalArgumentException("Trailing JSON at " + pos[0]);
		return v;
	}

	static Object readValue(String s, int[] p) {
		skipWs(s, p);
		if (p[0] >= s.length()) throw new IllegalArgumentException("Unexpected end of JSON");
		char c = s.charAt(p[0]);
		if (c == '{') {
			Map<String, Object> m = new LinkedHashMap<>();
			p[0]++;
			skipWs(s, p);
			if (s.charAt(p[0]) == '}') { p[0]++; return m; }
			while (true) {
				skipWs(s, p);
				String key = readString(s, p);
				skipWs(s, p);
				expect(s, p, ':');
				m.put(key, readValue(s, p));
				skipWs(s, p);
				if (s.charAt(p[0]) == ',') { p[0]++; continue; }
				expect(s, p, '}');
				return m;
			}
		}
		if (c == '[') {
			List<Object> l = new ArrayList<>();
			p[0]++;
			skipWs(s, p);
			if (s.charAt(p[0]) == ']') { p[0]++; return l; }
			while (true) {
				l.add(readValue(s, p));
				skipWs(s, p);
				if (s.charAt(p[0]) == ',') { p[0]++; continue; }
				expect(s, p, ']');
				return l;
			}
		}
		if (c == '"') return readString(s, p);
		if (s.startsWith("true", p[0])) { p[0] += 4; return Boolean.TRUE; }
		if (s.startsWith("false", p[0])) { p[0] += 5; return Boolean.FALSE; }
		if (s.startsWith("null", p[0])) { p[0] += 4; return null; }
		int start = p[0];
		while (p[0] < s.length() && "+-0123456789.eE".indexOf(s.charAt(p[0])) >= 0) p[0]++;
		if (start == p[0]) throw new IllegalArgumentException("Unexpected '" + c + "' at " + start);
		String num = s.substring(start, p[0]);
		// keep integers as text-identical values (e.g. executionId 42 -> "42", not "42.0")
		return num.matches("-?\\d+") ? (Object) Long.valueOf(num) : (Object) Double.valueOf(num);
	}

	static String readString(String s, int[] p) {
		expect(s, p, '"');
		StringBuilder sb = new StringBuilder();
		while (true) {
			char c = s.charAt(p[0]++);
			if (c == '"') return sb.toString();
			if (c != '\\') { sb.append(c); continue; }
			char e = s.charAt(p[0]++);
			switch (e) {
				case 'n': sb.append('\n'); break;
				case 't': sb.append('\t'); break;
				case 'r': sb.append('\r'); break;
				case 'b': sb.append('\b'); break;
				case 'f': sb.append('\f'); break;
				case 'u': sb.append((char) Integer.parseInt(s.substring(p[0], p[0] + 4), 16)); p[0] += 4; break;
				default: sb.append(e);
			}
		}
	}

	static void skipWs(String s, int[] p) {
		while (p[0] < s.length() && Character.isWhitespace(s.charAt(p[0]))) p[0]++;
	}

	static void expect(String s, int[] p, char c) {
		if (p[0] >= s.length() || s.charAt(p[0]) != c)
			throw new IllegalArgumentException("Expected '" + c + "' at " + p[0]);
		p[0]++;
	}

	static void selfTest() {
		Map<String, Object> o = asMap(parseJson(
				"{\"executionId\": 42, \"status\":\"COMPLETED\", \"x\":[true,null,-1.5], \"s\":\"a\\\"b\\u0041\"}"));
		check("42".equals(str(o.get("executionId"))), "integer id");
		check("COMPLETED".equals(o.get("status")), "string");
		check(asList(o.get("x")).size() == 3 && asList(o.get("x")).get(1) == null, "array");
		check("a\"bA".equals(o.get("s")), "escapes");
		List<Object> suites = asList(parseJson(
				"[{\"testSuiteName\":\"S1\",\"browsers\":[\"chrome\",\"firefox\"]},{\"testSuiteName\":\"S2\"}]"));
		check(asList(asMap(suites.get(0)).get("browsers")).size() == 2, "browsers list");
		check(asList(asMap(suites.get(1)).get("browsers")).isEmpty(), "missing browsers");
		Map<String, String> q = new LinkedHashMap<>();
		q.put("a b", "x&y");
		q.put("n", null);
		check("u?a+b=x%26y&n=".equals(buildUrl("u", q)), "url encoding");
		check("p\"w".equals(eventInput("{\"ref\":\"m\",\"inputs\":{\"password\":\"p\\\"w\"},\"n\":1.5e3}", "password")), "event input");
		check("".equals(eventInput("{\"ref\":\"m\",\"commits\":[]}", "password")), "event without inputs");
		check("a\"\\\n".equals(parseJson(quote("a\"\\\n"))), "quote");
		check("a%25%0Ab".equals(escape("a%\nb")), "escape");
		check("a\\| b".equals(cell("a|\nb")), "cell");
		String[] pull = pullRequest("{\"pull_request\":{\"number\":7,\"head\":{\"sha\":\"abc\"}}}");
		check("7".equals(pull[0]) && "abc".equals(pull[1]), "pull request");
		check("".equals(pullRequest("")[0]) && "".equals(pullRequest("{\"ref\":1}")[1]), "no pull request");
		System.out.println("self-test OK");
	}

	static void check(boolean ok, String what) {
		if (!ok) throw new AssertionError("self-test failed: " + what);
	}
}
