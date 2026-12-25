package com.example.cryptoapp.Browser;

import android.content.Context;
import android.content.ContextWrapper;
import android.content.SharedPreferences;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import org.junit.Test;
import org.junit.runner.RunWith;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import static org.junit.Assert.assertEquals;

/** Uses isolated preferences so the tests do not change actual browser history or bookmarks. */
@RunWith(AndroidJUnit4.class)
public class BrowserStoreConcurrencyTest {
    @Test public void independentStoreInstancesDoNotLoseWrites() throws Exception {
        Context base = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String prefix = "toolbox-store-test-" + UUID.randomUUID() + "-";
        HashSet<String> names = new HashSet<>();
        Context isolated = new ContextWrapper(base) {
            @Override public Context getApplicationContext() { return this; }
            @Override public SharedPreferences getSharedPreferences(String name, int mode) {
                synchronized (names) { names.add(prefix + name); }
                return base.getSharedPreferences(prefix + name, mode);
            }
        };
        ExecutorService executor = Executors.newFixedThreadPool(4);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> jobs = new ArrayList<>();
        try {
            for (int worker = 0; worker < 4; worker++) {
                final int first = worker * 15;
                jobs.add(executor.submit(() -> {
                    BrowserDownloadStore downloads = new BrowserDownloadStore(isolated);
                    BrowserHistoryStore history = new BrowserHistoryStore(isolated);
                    BrowserFavoriteStore favorites = new BrowserFavoriteStore(isolated);
                    start.await();
                    for (int i = first; i < first + 15; i++) {
                        String url = "https://example.test/" + i;
                        downloads.upsert(new BrowserDownloadStore.DownloadRecord(i, "file-" + i,
                                url, "application/octet-stream", BrowserDownloadStore.STATUS_COMPLETED,
                                1, 1, "", "", i, i));
                        history.add("page-" + i, url);
                        favorites.add("bookmark-" + i, url, null);
                    }
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> job : jobs) job.get(30, TimeUnit.SECONDS);
            assertEquals(60, new BrowserDownloadStore(isolated).getAll().size());
            List<BrowserHistoryEntry> history = new BrowserHistoryStore(isolated).getAll();
            List<BrowserFavorite> favorites = new BrowserFavoriteStore(isolated).getAll();
            assertEquals(60, history.size());
            assertEquals(60, favorites.size());
            HashSet<Long> historyIds = new HashSet<>();
            for (BrowserHistoryEntry entry : history) historyIds.add(entry.getId());
            HashSet<Long> favoriteIds = new HashSet<>();
            for (BrowserFavorite item : favorites) favoriteIds.add(item.getId());
            assertEquals(60, historyIds.size());
            assertEquals(60, favoriteIds.size());
        } finally {
            executor.shutdownNow();
            executor.awaitTermination(5, TimeUnit.SECONDS);
            synchronized (names) {
                for (String name : names) base.deleteSharedPreferences(name);
            }
        }
    }
}
