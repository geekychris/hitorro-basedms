package com.hitorro.basedms.scheduler;

import com.hitorro.basedms.job.JobService;
import com.hitorro.jsontypesystem.JVS;
import com.hitorro.util.startupframework.ServiceContext;
import com.hitorro.util.startupframework.ServiceWrapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * HITORRO-107: scheduling a root task whose class cannot be used as a job made SchedulerService log
 * "Job has bad jobclass" at ERROR on every startup. The stock config's "logpurger" root task names
 * com.hitorro.util.core.events.EventSchedulerJob, which still exists but is no longer an org.quartz.Job.
 * Such a stale entry is skipped with a WARN that names the class, and nothing is logged at ERROR.
 */
class SchedulerBadJobClassTest {
    @Test
    void missingJobClassIsSkippedWithAWarningNotAnError() throws Exception {
        // a class that was renamed or removed
        assertSkippedWithWarning("com.hitorro.example.jobs.RenamedAwayJob");
    }

    @Test
    void jobClassThatIsNotAQuartzJobIsSkippedWithAWarningNotAnError() throws Exception {
        // the live case (the stock "logpurger" root task): the class loads but is not an org.quartz.Job
        assertSkippedWithWarning("com.hitorro.util.core.events.EventSchedulerJob");
    }

    private static void assertSkippedWithWarning(String jobClass) throws Exception {
        ServiceContext sc = new ServiceContext();
        ServiceContext.setServiceContext(sc);
        sc.addModule(JobService.class.getName());
        ServiceWrapper w = sc.getModuleMap().get(JobService.class);
        JobService js = new JobService();
        js.init(false, false, 0, 0);
        java.lang.reflect.Field f = ServiceWrapper.class.getDeclaredField("o");
        f.setAccessible(true);
        f.set(w, js);
        java.lang.reflect.Field fi = ServiceWrapper.class.getDeclaredField("initialized");
        fi.setAccessible(true);
        fi.setBoolean(w, true);

        JVS job = new JVS();
        job.set("class", jobClass);
        job.set("scheduleseconds", "60");
        java.util.List<String> errors = new java.util.concurrent.CopyOnWriteArrayList<>();
        java.util.List<String> warnings = new java.util.concurrent.CopyOnWriteArrayList<>();
        org.apache.log4j.AppenderSkeleton capture = new org.apache.log4j.AppenderSkeleton() {
            @Override
            protected void append(org.apache.log4j.spi.LoggingEvent e) {
                if (e.getLevel().isGreaterOrEqual(org.apache.log4j.Level.ERROR)) {
                    errors.add(e.getLoggerName() + ": " + e.getRenderedMessage());
                } else if (e.getLevel().equals(org.apache.log4j.Level.WARN)) {
                    warnings.add(e.getLoggerName() + ": " + e.getRenderedMessage());
                }
            }

            @Override
            public void close() {
            }

            @Override
            public boolean requiresLayout() {
                return false;
            }
        };
        org.apache.log4j.Logger root = org.apache.log4j.Logger.getRootLogger();
        root.addAppender(capture);
        String result;
        try {
            result = new SchedulerService().scheduleJob("stale", job);
        } finally {
            root.removeAppender(capture);
        }
        assertNull(result, "stale job entry reported as error: " + result);
        assertTrue(errors.isEmpty(), "ERROR lines logged for a stale job entry: " + errors);
        assertTrue(warnings.stream().anyMatch(m -> m.contains("'stale'") && m.contains(jobClass)),
                "no WARN naming the skipped job and its class: " + warnings);
    }
}
