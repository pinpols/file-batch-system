package io.github.pinpols.batch.securityscan;

import java.util.List;

public final class SecurityScanOrchestrator {

    private final ProcessCommandExecutor executor;

    public SecurityScanOrchestrator(ProcessCommandExecutor executor) {
        this.executor = executor;
    }

    public ScanReport run(SecurityScanOptions options) {
        ScanReport report = new ScanReport();
        List<ScanStep> steps = options.mode() == ScanMode.ALL
                ? List.of(
                        ScanStep.SECRET,
                        ScanStep.DEPS,
                        ScanStep.SAST,
                        ScanStep.FILESYSTEM,
                        ScanStep.IMAGE,
                        ScanStep.DAST)
                : List.of(stepOf(options.mode()));

        for (ScanStep step : steps) {
            if (!runStep(step, options, report)) {
                return report;
            }
        }
        return report;
    }

    private boolean runStep(ScanStep step, SecurityScanOptions options, ScanReport report) {
        boolean groupedScanFailed = false;
        for (ExternalCommand command : step.buildCommands(options)) {
            System.out.println("==> " + step.displayName() + " / " + command.label());
            ScanResult result = executor.execute(command, options.dryRun());
            report.add(result);
            if (step == ScanStep.SAST
                    && "semgrep".equals(command.label())
                    && result.exitCode() != 0
                    && !result.skipped()) {
                if (!options.continueOnError()) {
                    return false;
                }
                break;
            }
            boolean shouldStopAfterFailure = !options.continueOnError() && result.exitCode() != 0 && !result.skipped();
            if (shouldStopAfterFailure) {
                if (step != ScanStep.SECRET && step != ScanStep.FILESYSTEM) {
                    return false;
                }
                groupedScanFailed = true;
            }
        }
        return !groupedScanFailed;
    }

    private static ScanStep stepOf(ScanMode mode) {
        return switch (mode) {
            case SECRET -> ScanStep.SECRET;
            case DEPS -> ScanStep.DEPS;
            case SAST -> ScanStep.SAST;
            case FILESYSTEM -> ScanStep.FILESYSTEM;
            case IMAGE -> ScanStep.IMAGE;
            case DAST -> ScanStep.DAST;
            case ALL -> throw new IllegalArgumentException("ALL is not a single step");
        };
    }
}
