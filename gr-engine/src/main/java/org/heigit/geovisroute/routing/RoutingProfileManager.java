/*  This file is part of Openrouteservice.
 *
 *  Openrouteservice is free software; you can redistribute it and/or modify it under the terms of the
 *  GNU Lesser General Public License as published by the Free Software Foundation; either version 2.1
 *  of the License, or (at your option) any later version.

 *  This library is distributed in the hope that it will be useful, but WITHOUT ANY WARRANTY;
 *  without even the implied warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.
 *  See the GNU Lesser General Public License for more details.

 *  You should have received a copy of the GNU Lesser General Public License along with this library;
 *  if not, see <https://www.gnu.org/licenses/>.
 */
package org.heigit.geovisroute.routing;

import org.apache.commons.lang3.exception.ExceptionUtils;
import org.apache.log4j.Logger;
import org.heigit.geovisroute.config.EngineProperties;
import org.heigit.geovisroute.config.profile.ProfileProperties;
import org.heigit.geovisroute.util.RuntimeUtility;
import org.heigit.geovisroute.util.TimeUtility;

import java.io.FileNotFoundException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.*;

public class RoutingProfileManager {
    private static final Logger LOGGER = Logger.getLogger(RoutingProfileManager.class.getName());
    public static final String KEY_SKIPPED_EXTRA_INFO = "skipped_extra_info";
    private LinkedHashMap<String, RoutingProfile> routingProfiles = new LinkedHashMap<>();
    private static RoutingProfileManager instance;

    public RoutingProfileManager(EngineProperties config, String graphVersion) {
        this(config, graphVersion, false, true);
    }

    public RoutingProfileManager(EngineProperties config, String graphVersion,
                                 boolean forceRebuild, boolean exitOnFailure) {
        synchronized (RoutingProfileManager.class) {
            if (instance != null) {
                return;
            }
            instance = this;
        }
        try {
            initializeInternal(config, graphVersion, exitOnFailure, forceRebuild);
        } finally {
            if (!RoutingProfileManagerStatus.isReady()) {
                synchronized (RoutingProfileManager.class) {
                    if (instance == this) {
                        instance = null;
                    }
                }
            }
        }
    }

    public static synchronized RoutingProfileManager getInstance() {
        if (instance == null) {
            throw new UnsupportedOperationException("RoutingProfileManager has not been initialized!");
        }
        return instance;
    }

    public static synchronized boolean isInitialized() {
        return instance != null;
    }

    public synchronized void initialize(EngineProperties config, String graphVersion) {
        initializeInternal(config, graphVersion, true, false);
    }

    public synchronized void rebuild(EngineProperties config, String graphVersion) {
        rebuild(config, graphVersion, false);
    }

    public synchronized void rebuild(EngineProperties config, String graphVersion, boolean forceRebuild) {
        RoutingProfileManagerStatus.setReady(false);
        closeProfiles();
        initializeInternal(config, graphVersion, false, forceRebuild);
    }

    private void initializeInternal(EngineProperties config, String graphVersion,
                                    boolean exitOnFailure, boolean forceRebuild) {
        RuntimeUtility.printRAMInfo("", LOGGER);
        long startTime = System.currentTimeMillis();
        routingProfiles = new LinkedHashMap<>();
        try {
            Map<String, ProfileProperties> profiles = config.getInitializedActiveProfiles();
            if (profiles.isEmpty()) {
                fail("No profiles configured. Exiting.");
                return;
            }
            int initializationThreads = config.getInitThreads();
            LOGGER.info("====> 正在初始化 %d 个配置（%d 个线程）...".formatted(profiles.size(), initializationThreads));
            RoutingProfileLoadContext loadContext = new RoutingProfileLoadContext();
            ExecutorService executor = Executors.newFixedThreadPool(initializationThreads);
            ExecutorCompletionService<RoutingProfile> compService = new ExecutorCompletionService<>(executor);
            int nTotalTasks = 0;
            for (Map.Entry<String, ProfileProperties> profile : profiles.entrySet()) {
                if (profile.getValue().getProfilesTypes() != null && profile.getValue().getEnabled()) {
                    Callable<RoutingProfile> task = new RoutingProfileLoader(
                            profile.getKey(), profile.getValue(), config, graphVersion,
                            loadContext, forceRebuild);
                    compService.submit(task);
                    nTotalTasks++;
                }
            }
            LOGGER.info("已提交 %d 个配置任务。".formatted(nTotalTasks));

            int nCompletedTasks = 0;
            while (nCompletedTasks < nTotalTasks) {
                Future<RoutingProfile> future = compService.take();

                try {
                    RoutingProfile rp = future.get();
                    nCompletedTasks++;
                    routingProfiles.put(rp.name(), rp);
                } catch (ExecutionException e) {
                    LOGGER.debug(e);
                    if (ExceptionUtils.indexOfThrowable(e, FileNotFoundException.class) != -1) {
                        throw new IllegalStateException("Output files can not be written. Make sure ors.engine.graphs_data_access is set to a writable type! ");
                    }
                    throw e;
                } catch (InterruptedException e) {
                    LOGGER.debug(e);
                    Thread.currentThread().interrupt();
                    throw e;
                }
            }
            executor.shutdown();
            loadContext.releaseElevationProviderCacheAfterAllVehicleProfilesHaveBeenProcessed();

            LOGGER.info("总耗时: " + TimeUtility.getElapsedTime(startTime, true) + "。");
            LOGGER.info("========================================================================");
            RoutingProfileManagerStatus.setReady(true);
        } catch (ExecutionException ex) {
            fail("ExecutionException while initializing RoutingProfileManager: " + ex.getMessage());
            Thread.currentThread().interrupt();
            if (!exitOnFailure) {
                throw new IllegalStateException("Routing profile rebuild failed", ex);
            }
            return;
        } catch (Exception ex) {
            fail("Unhandled exception at RoutingProfileManager initialization: " + ex.getMessage());
            Thread.currentThread().interrupt();
            if (exitOnFailure) {
                System.exit(1);
            }
            throw new IllegalStateException("Routing profile rebuild failed", ex);
        }
        RuntimeUtility.clearMemory(LOGGER);
        if (LOGGER.isInfoEnabled())
            printStatistics();
    }

    private void printStatistics() {
        LOGGER.info("====> 各配置的内存占用:");
        long totalUsedMemory = Runtime.getRuntime().totalMemory() - Runtime.getRuntime().freeMemory();
        long totalProfilesMemory = 0;

        int i = 0;
        for (RoutingProfile profile : getUniqueProfiles()) {
            i++;
            long profileMemory = profile.getMemoryUsage();
            totalProfilesMemory += profileMemory;
            LOGGER.info("[%d] %s (%.1f%%)".formatted(i, RuntimeUtility.getMemorySize(profileMemory), ((double) profileMemory / totalUsedMemory) * 100));
        }
        LOGGER.info("总计: %s (%.1f%%)".formatted(RuntimeUtility.getMemorySize(totalProfilesMemory), ((double) totalProfilesMemory / totalUsedMemory) * 100));
        LOGGER.info("========================================================================");
    }

    public RoutingProfile getRoutingProfile(String profileName) {
        if (!routingProfiles.containsKey(profileName))
            return null;
        return routingProfiles.get(profileName);
    }

    public List<RoutingProfile> getUniqueProfiles() {
        return new ArrayList<>(routingProfiles.values());
    }

    public void destroy() {
        closeProfiles();
        instance = null;
    }

    private void closeProfiles() {
        for (RoutingProfile rp : routingProfiles.values()) {
            try {
                rp.close();
            } catch (Exception e) {
                LOGGER.warn("关闭 Profile " + rp.name() + " 失败，将继续释放其他 Profile: " + e.getMessage());
            }
        }
        routingProfiles.clear();
    }

    private void fail(String message) {
        LOGGER.error("");
        LOGGER.error(message);
        LOGGER.error("");
        RoutingProfileManagerStatus.setFailed(true);
        RoutingProfileManagerStatus.setShutdown(true);
    }
}
