package autoprob.fromgame;

import java.nio.file.Path;
import java.util.Properties;

/** Separate entry points share the same candidate numbers and durable state. */
public final class GamePipeline {
    private final Properties props;

    public GamePipeline(Properties props) {
        this.props = props;
    }

    public void run(boolean submit) throws Exception {
        String stage = props.getProperty("stage", "status");
        int limit = Integer.parseInt(props.getProperty("limit", "0"));
        if (limit < 0) throw new IllegalArgumentException("limit must be nonnegative");
        String[] locks = switch (stage) {
            case "scan", "sync" -> new String[]{"scan"};
            case "archive", "build", "simplify" -> new String[]{"build"};
            case "cleanup", "review", "compare" -> new String[]{"review"};
            case "draft" -> new String[]{"draft"};
            case "process" -> new String[]{"build", "draft"};
            case "run" -> new String[]{"scan", "build", "draft"};
            case "status", "list", "stop", "page" -> new String[]{};
            default -> throw new IllegalArgumentException("Unknown pipeline stage " + stage);
        };
        if (submit && !stage.equals("draft") && !stage.equals("process") && !stage.equals("run")) {
            throw new IllegalArgumentException("Only draft, process and run accept submit=true");
        }
        props.setProperty("output.post2drafts", "false");
        props.setProperty("fromgame.twins", "true");
        props.setProperty("fromgame.check_levels", "true");
        try (var backlog = new GameBacklog(props, locks)) {
            switch (stage) {
                case "scan", "run" -> {
                    if (!props.getProperty("fromgame.search_only", "").isBlank()) {
                        throw new IllegalArgumentException("Use game-search with a separate record for search_only");
                    }
                    props.setProperty("fromgame.search_any", "true");
                    GameProcessor processor = null;
                    if (stage.equals("run")) {
                        sync(backlog);
                        processor = new GameProcessor(props, backlog, limit, submit);
                        processor.drain("process");
                    }
                    if (processor == null || !processor.full()) {
                        props.setProperty("fromgame.search_stop_after", String.valueOf(processor == null ? limit : processor.remaining()));
                        new GameSearch(props).run(backlog, processor == null ? null : processor::buildNew);
                    }
                }
                case "build", "draft", "process" -> new GameProcessor(props, backlog, limit, submit).drain(stage);
                case "cleanup" -> ShapeCleanup.suggest(backlog, Integer.parseInt(props.getProperty("candidate", "0")), limit);
                case "review" -> new GameReview(props, backlog).review();
                case "compare" -> ComparisonPage.generate(backlog, limit);
                case "page" -> backlog.refreshPage();
                case "simplify" -> new GameProcessor(props, backlog, 1, false)
                        .simplify(Integer.parseInt(props.getProperty("candidate", "0")));
                case "sync" -> sync(backlog);
                case "archive" -> backlog.archive(Integer.parseInt(props.getProperty("through", "0")));
                case "stop" -> backlog.requestStop();
                case "list" -> {
                    for (var item : backlog.items(props.getProperty("state", "queued"), 0, limit)) {
                        System.out.printf("#%d %s after move %d, %s to %s, %s%s%s%n", item.number(), item.file(), item.turn(),
                                item.finding().get("mover").getAsString(), item.finding().get("solver").getAsString(), item.finding().get("answers"),
                                item.detail() == null ? "" : "  " + item.detail(), item.reviewUrl() == null ? "" : "  " + item.reviewUrl());
                        if (Boolean.parseBoolean(props.getProperty("boards", "false"))) {
                            System.out.println(GameProcessor.load(item).cut().alone());
                        }
                    }
                }
            }
        }
        try (var backlog = new GameBacklog(props)) {
            backlog.status();
        }
    }

    private void sync(GameBacklog backlog) throws Exception {
        String record = props.getProperty("fromgame.search_record");
        backlog.sync(record == null ? Path.of(props.getProperty("path"), "autoprob_search.jsonl") : Path.of(record));
    }
}
