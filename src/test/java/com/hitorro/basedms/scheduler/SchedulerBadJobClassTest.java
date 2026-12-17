package com.hitorro.basedms.scheduler;

import com.hitorro.basedms.job.JobService;
import com.hitorro.jsontypesystem.JVS;
import com.hitorro.util.startupframework.ServiceContext;
import com.hitorro.util.startupframework.ServiceWrapper;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * HITORRO-107: scheduling a root task whose class cannot be loaded makes SchedulerService log
 * "Job has bad jobclass" at ERROR. Startup must not log errors, so a stale job entry has to be
 * tolerated (skipped with a warning) rather than reported as an error.
 */
class SchedulerBadJobClassTest {
    @Test
    void staleRootTaskDoesNotReturnBadJobClassError() throws Exception {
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
        job.set("class", "com.hitorro.example.jobs.RenamedAwayJob");
        job.set("scheduleseconds", "60");
        java.util.List<String> errors = new java.util.concurrent.CopyOnWriteArrayList<>();
        org.apache.log4j.AppenderSkeleton capture = new org.apache.log4j.AppenderSkeleton() {
            @Override
            protected void append(org.apache.log4j.spi.LoggingEvent e) {
                if (e.getLevel().isGreaterOrEqual(org.apache.log4j.Level.ERROR)) {
                    errors.add(e.getLoggerName() + ": " + e.getRenderedMessage());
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
    }
}
