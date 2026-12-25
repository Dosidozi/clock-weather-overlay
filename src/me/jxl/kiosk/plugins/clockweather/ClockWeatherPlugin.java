// SPDX-License-Identifier: MIT
package me.jxl.kiosk.plugins.clockweather;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.format.DateFormat;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.Collections;
import java.util.Date;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;

import me.jxl.kiosk.plugins.KioskPlugin;
import me.jxl.kiosk.plugins.OverlayFactory;
import me.jxl.kiosk.plugins.OverlaySpec;
import me.jxl.kiosk.plugins.PluginHost;

/**
 * Small, touch-through clock and weather card for the stock Kiosk Satellite
 * screensaver. The photo source and other overlay plugins remain independent.
 */
public final class ClockWeatherPlugin implements KioskPlugin {
    private static final String OVERLAY_KEY = "clock_weather";
    private static final long SCREENSAVER_POLL_MS = 1000L;

    private volatile PluginHost host;
    private ScheduledExecutorService scheduler;
    private volatile boolean running;
    private volatile boolean overlayShown;
    private volatile boolean screensaverQueryPending;
    private volatile boolean overlayUnavailable;
    private volatile ClockWeatherView activeView;
    private volatile boolean screensaverActive;
    private volatile boolean screensaverAppearanceKnown;
    private volatile boolean nowPlaying;
    private volatile int screensaverAppearanceRevision;
    private volatile String screensaverView;

    private String weatherEntity = "";
    private volatile AppearanceSettings appearanceSettings = AppearanceSettings.defaults();
    private int edgeInsetDp = 24;

    private volatile WeatherPresentation weather = WeatherPresentation.notConfigured();

    @Override
    public synchronized void start(PluginHost host, Map<String, Object> settings) {
        this.host = host;
        running = true;
        configure(settings);
        subscribeScreensaverEvents(host);
        readScreensaverAppearance(host);

        scheduler = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "clock-weather-overlay");
            thread.setDaemon(true);
            return thread;
        });
        scheduler.scheduleWithFixedDelay(this::checkScreensaver, 0,
                SCREENSAVER_POLL_MS, TimeUnit.MILLISECONDS);
        host.log("Clock & Weather Overlay started");
    }

    @Override
    public synchronized void configure(Map<String, Object> settings) {
        if (settings == null) settings = Collections.emptyMap();

        int previousInset = edgeInsetDp;
        String nextEntity = stringSetting(settings, "weatherEntity", "").trim();
        boolean entityChanged = !nextEntity.equals(weatherEntity);
        if (entityChanged && host != null && !weatherEntity.isEmpty()) {
            try {
                host.unsubscribe("ha.entity." + weatherEntity);
            } catch (RuntimeException ignored) {
                // The host revokes subscriptions when a session stops.
            }
        }

        weatherEntity = nextEntity;
        appearanceSettings = AppearanceSettings.from(settings);
        edgeInsetDp = appearanceSettings.edgeInsetDp;

        if (entityChanged) {
            weather = weatherEntity.isEmpty()
                    ? WeatherPresentation.notConfigured()
                    : WeatherPresentation.loading();
            if (host != null && !weatherEntity.isEmpty()) {
                try {
                    host.subscribe("ha.entity." + weatherEntity);
                } catch (RuntimeException error) {
                    host.status("Could not subscribe to the weather entity: " + error.getMessage(), true);
                }
                // Read after subscribing: the subscription also streams future
                // updates, while this request gives us a fresh initial snapshot.
                readWeatherEntity(weatherEntity);
            }
        }
        if (overlayShown && previousInset != edgeInsetDp) {
            replaceOverlay();
        } else {
            refreshVisibleView();
        }
    }

    @Override
    public void execute(String command, Map<String, Object> arguments) {
        // No user actions are required for this passive overlay.
        throw new IllegalArgumentException("Unknown command: " + command);
    }

    @Override
    public void onEvent(String event, Map<String, Object> payload) {
        if ("ks.screensaver.state".equals(event)) {
            screensaverActive = Boolean.TRUE.equals(payload.get("active"));
            syncOverlayVisibility();
            return;
        }
        if ("ks.screensaver.appearance".equals(event)) {
            screensaverAppearanceRevision++;
            updateScreensaverAppearance(payload);
            syncOverlayVisibility();
            return;
        }

        String expected = "ks.ha.entity." + weatherEntity;
        if (!weatherEntity.isEmpty() && expected.equals(event)) {
            weather = WeatherPresentation.fromSnapshot(payload);
            refreshVisibleView();
        }
    }

    @Override
    public synchronized void stop() {
        running = false;
        if (scheduler != null) {
            scheduler.shutdownNow();
            scheduler = null;
        }
        // Kiosk Satellite revokes the host before stop(); its overlays are
        // removed automatically as part of ending the plugin session. Stop
        // the local clock callback as well, in case the view is being torn down.
        ClockWeatherView view = activeView;
        if (view != null) view.stopClock();
        activeView = null;
        host = null;
        overlayShown = false;
    }

    private void readWeatherEntity(String entityId) {
        PluginHost currentHost = host;
        if (currentHost == null) return;
        Map<String, Object> args = new LinkedHashMap<>();
        args.put("entityId", entityId);
        currentHost.executeCommand("getHaEntityState", args, (ok, data, error) -> {
            if (!running || !entityId.equals(weatherEntity)) return;
            if (!ok) {
                weather = WeatherPresentation.unavailable();
                refreshVisibleView();
                currentHost.status("Weather read failed: " + error, true);
                return;
            }
            if (data instanceof Map) {
                // A detached snapshot is returned by the SDK. Copy only the
                // fields needed by the view and do not retain/log attributes.
                @SuppressWarnings("unchecked")
                Map<String, Object> snapshot = (Map<String, Object>) data;
                weather = WeatherPresentation.fromSnapshot(snapshot);
                refreshVisibleView();
            }
        });
    }

    private void checkScreensaver() {
        PluginHost currentHost = host;
        if (!running || currentHost == null || screensaverQueryPending) return;
        screensaverQueryPending = true;
        try {
            currentHost.executeCommand("isScreensaverActive", Collections.emptyMap(), (ok, data, error) -> {
                screensaverQueryPending = false;
                if (!running) return;
                if (!ok || !(data instanceof Boolean)) {
                    // Keep the current overlay state during transient errors.
                    return;
                }
                screensaverActive = (Boolean) data;
                syncOverlayVisibility();
            });
        } catch (RuntimeException error) {
            screensaverQueryPending = false;
            if (running) currentHost.status("Screensaver state check failed: " + error.getMessage(), true);
        }
    }

    private void subscribeScreensaverEvents(PluginHost pluginHost) {
        try {
            pluginHost.subscribe("screensaver.state");
        } catch (RuntimeException error) {
            pluginHost.status("Could not subscribe to screensaver state: " + error.getMessage(), true);
        }
        try {
            pluginHost.subscribe("screensaver.appearance");
        } catch (RuntimeException error) {
            pluginHost.status("Could not subscribe to screensaver appearance: " + error.getMessage(), true);
        }
    }

    private void readScreensaverAppearance(PluginHost pluginHost) {
        // Subscribe before reading. Ignore this snapshot if a newer appearance event arrives first.
        final int seen = screensaverAppearanceRevision;
        try {
            pluginHost.executeCommand("getScreensaverAppearance", Collections.emptyMap(), (ok, data, error) -> {
                if (!running || seen != screensaverAppearanceRevision) return;
                if (ok && data instanceof Map) {
                    updateScreensaverAppearance((Map<?, ?>) data);
                    syncOverlayVisibility();
                } else {
                    pluginHost.status("Could not read screensaver appearance: " + error, true);
                }
            });
        } catch (RuntimeException error) {
            pluginHost.status("Could not read screensaver appearance: " + error.getMessage(), true);
        }
    }

    private void updateScreensaverAppearance(Map<?, ?> appearance) {
        Object view = appearance.get("view");
        screensaverView = view instanceof String ? (String) view : null;
        // Older hosts leave this field out; it is false unless the host confirms Now Playing is visible.
        nowPlaying = Boolean.TRUE.equals(appearance.get("nowPlaying"));
        screensaverAppearanceKnown = true;
    }

    private synchronized void syncOverlayVisibility() {
        // Keep the overlay out of the Black screensaver and the Now Playing player.
        boolean shouldShow = screensaverActive
                && screensaverAppearanceKnown
                && !"black".equals(screensaverView)
                && !nowPlaying;
        if (shouldShow && !overlayShown) {
            showOverlay();
        } else if (!shouldShow && overlayShown) {
            hideOverlay();
        }
    }

    private synchronized void showOverlay() {
        if (!running || host == null || overlayShown || overlayUnavailable) return;
        installOverlay();
    }

    private synchronized void replaceOverlay() {
        if (!running || host == null || !overlayShown || overlayUnavailable) return;
        installOverlay();
    }

    private void installOverlay() {
        try {
            OverlaySpec spec = OverlaySpec.at(OverlaySpec.BOTTOM_LEFT)
                    .inset(edgeInsetDp)
                    .onTop(true)
                    .touchable(false)
                    .closeOnBack(false);

            host.showOverlay(OVERLAY_KEY, spec, new OverlayFactory() {
                @Override
                public View create(Context context, me.jxl.kiosk.plugins.KsTheme theme) {
                    ClockWeatherView view = new ClockWeatherView(context, theme);
                    view.setDisplay(appearanceSettings, weather);
                    activeView = view;
                    return view;
                }

                @Override
                public void onThemeChanged(View view, me.jxl.kiosk.plugins.KsTheme theme) {
                    if (view instanceof ClockWeatherView) {
                        ((ClockWeatherView) view).setTheme(theme);
                    }
                }

                @Override
                public void onDestroy(View view) {
                    if (view instanceof ClockWeatherView) {
                        ((ClockWeatherView) view).stopClock();
                    }
                    if (activeView == view) activeView = null;
                }
            });
            overlayShown = true;
        } catch (UnsupportedOperationException | LinkageError error) {
            overlayUnavailable = true;
            host.status("This Kiosk Satellite build does not support the required overlay API.", true);
        } catch (RuntimeException error) {
            host.status("Could not show the clock and weather overlay: " + error.getMessage(), true);
        }
    }

    private synchronized void hideOverlay() {
        if (host == null || !overlayShown) return;
        try {
            host.hideOverlay(OVERLAY_KEY);
        } catch (RuntimeException ignored) {
            // The host may already be closing the plugin session.
        }
        overlayShown = false;
    }

    private void refreshVisibleView() {
        ClockWeatherView view = activeView;
        if (view != null) {
            view.setDisplay(appearanceSettings, weather);
        }
    }

    private static String stringSetting(Map<String, Object> settings, String key, String fallback) {
        Object value = settings.get(key);
        return value instanceof String ? (String) value : fallback;
    }

    private static boolean booleanSetting(Map<String, Object> settings, String key, boolean fallback) {
        Object value = settings.get(key);
        return value instanceof Boolean ? (Boolean) value : fallback;
    }

    private static int numberSetting(Map<String, Object> settings, String key, int fallback) {
        Object value = settings.get(key);
        return value instanceof Number ? ((Number) value).intValue() : fallback;
    }

    private static int clamp(int value, int minimum, int maximum) {
        return Math.max(minimum, Math.min(maximum, value));
    }

    /** Immutable display configuration, rebuilt whenever settings change. */
    private static final class AppearanceSettings {
        final boolean showDate;
        final int clockSizeSp;
        final String clockColor;
        final String clockFontWeight;
        final int dateSizeSp;
        final String dateColor;
        final String dateFontWeight;
        final String fontFamily;
        final int weatherIconSizeDp;
        final String weatherIconColor;
        final int temperatureSizeSp;
        final String temperatureColor;
        final String temperatureFontWeight;
        final int conditionSizeSp;
        final String conditionColor;
        final String conditionFontWeight;
        final String backgroundColor;
        final int backgroundOpacity;
        final int cornerRadiusDp;
        final boolean borderEnabled;
        final String borderColor;
        final int borderOpacity;
        final int borderWidthDp;
        final String separatorStyle;
        final String separatorColor;
        final int separatorOpacity;
        final int separatorThicknessDp;
        final int separatorHeightDp;
        final int clockWeatherSpacingDp;
        final int horizontalPaddingDp;
        final int verticalPaddingDp;
        final int edgeInsetDp;
        final int weatherIconTextSpacingDp;

        private AppearanceSettings(Map<String, Object> values) {
            showDate = booleanSetting(values, "showDate", true);
            clockSizeSp = clamp(numberSetting(values, "clockSize", 44), 32, 64);
            clockColor = colorSetting(values, "clockColor", "#FFFFFF");
            clockFontWeight = choiceSetting(values, "clockFontWeight", "Light");
            dateSizeSp = clamp(numberSetting(values, "dateSize", 13), 10, 24);
            dateColor = colorSetting(values, "dateColor", "#E7ECEF");
            dateFontWeight = choiceSetting(values, "dateFontWeight", "Medium");
            fontFamily = choiceSetting(values, "fontFamily", "Kiosk Satellite");
            weatherIconSizeDp = clamp(numberSetting(values, "weatherIconSize", 43), 24, 64);
            weatherIconColor = colorSetting(values, "weatherIconColor", "#FFFFFF");
            temperatureSizeSp = clamp(numberSetting(values, "temperatureSize", 35), 20, 50);
            temperatureColor = colorSetting(values, "temperatureColor", "#FFFFFF");
            temperatureFontWeight = choiceSetting(values, "temperatureFontWeight", "Light");
            conditionSizeSp = clamp(numberSetting(values, "conditionSize", 12), 9, 20);
            conditionColor = colorSetting(values, "conditionColor", "#E7ECEF");
            conditionFontWeight = choiceSetting(values, "conditionFontWeight", "Medium");
            backgroundColor = colorSetting(values, "backgroundColor", "#000000");
            backgroundOpacity = clamp(numberSetting(values, "backgroundOpacity", 60), 0, 100);
            cornerRadiusDp = clamp(numberSetting(values, "cornerRadius", 22), 0, 40);
            borderEnabled = booleanSetting(values, "borderEnabled", false);
            borderColor = colorSetting(values, "borderColor", "#FFFFFF");
            borderOpacity = clamp(numberSetting(values, "borderOpacity", 20), 0, 100);
            borderWidthDp = clamp(numberSetting(values, "borderWidth", 1), 1, 4);
            separatorStyle = choiceSetting(values, "separatorStyle", "Subtle line");
            separatorColor = colorSetting(values, "separatorColor", "#FFFFFF");
            separatorOpacity = clamp(numberSetting(values, "separatorOpacity", 35), 0, 100);
            separatorThicknessDp = clamp(numberSetting(values, "separatorThickness", 1), 1, 4);
            separatorHeightDp = clamp(numberSetting(values, "separatorHeight", 50), 16, 72);
            clockWeatherSpacingDp = clamp(numberSetting(values, "clockWeatherSpacing", 18), 0, 48);
            horizontalPaddingDp = clamp(numberSetting(values, "horizontalPadding", 20), 0, 40);
            verticalPaddingDp = clamp(numberSetting(values, "verticalPadding", 14), 0, 32);
            edgeInsetDp = clamp(numberSetting(values, "edgeInset", 24), 8, 72);
            weatherIconTextSpacingDp = clamp(numberSetting(values, "weatherIconTextSpacing", 12), 0, 32);
        }

        static AppearanceSettings defaults() {
            return new AppearanceSettings(Collections.emptyMap());
        }

        static AppearanceSettings from(Map<String, Object> values) {
            return new AppearanceSettings(values == null ? Collections.emptyMap() : values);
        }
    }

    private static String choiceSetting(Map<String, Object> settings, String key, String fallback) {
        Object value = settings.get(key);
        return value instanceof String ? (String) value : fallback;
    }

    private static String colorSetting(Map<String, Object> settings, String key, String fallback) {
        Object value = settings.get(key);
        if (!(value instanceof String)) return fallback;
        String color = ((String) value).trim();
        return color.matches("#[0-9A-Fa-f]{6}") ? color.toUpperCase(Locale.ROOT) : fallback;
    }

    private static int parseHexColor(String value, int fallback) {
        try {
            return Color.parseColor(value);
        } catch (RuntimeException ignored) {
            return fallback;
        }
    }

    private static int withOpacity(int color, int opacity) {
        int alpha = Math.round(clamp(opacity, 0, 100) * 2.55f);
        return Color.argb(alpha, Color.red(color), Color.green(color), Color.blue(color));
    }

    /** A small detached presentation model, with no Home Assistant secrets. */
    private static final class WeatherPresentation {
        final String temperature;
        final String condition;
        final String iconKind;

        WeatherPresentation(String temperature, String condition, String iconKind) {
            this.temperature = temperature;
            this.condition = condition;
            this.iconKind = iconKind;
        }

        static WeatherPresentation notConfigured() {
            return new WeatherPresentation("--°", "Choose a weather entity", "cloud");
        }

        static WeatherPresentation loading() {
            return new WeatherPresentation("--°", "Loading weather", "cloud");
        }

        static WeatherPresentation unavailable() {
            return new WeatherPresentation("--°", "Weather unavailable", "cloud");
        }

        static WeatherPresentation fromSnapshot(Map<String, Object> snapshot) {
            if (snapshot == null || !"available".equals(snapshot.get("status"))) {
                return unavailable();
            }
            Object stateValue = snapshot.get("state");
            if (!(stateValue instanceof String)) return unavailable();
            String state = ((String) stateValue).toLowerCase(Locale.ROOT);
            if ("unknown".equals(state) || "unavailable".equals(state) || state.isEmpty()) {
                return unavailable();
            }

            Object attributesValue = snapshot.get("attributes");
            Map<?, ?> attributes = attributesValue instanceof Map ? (Map<?, ?>) attributesValue
                    : Collections.emptyMap();
            Object rawTemperature = attributes.get("temperature");
            String temperature = "--°";
            if (rawTemperature instanceof Number) {
                String unit = stringValue(attributes.get("temperature_unit"),
                        stringValue(attributes.get("unit_of_measurement"), "°C"));
                String suffix = unit.toUpperCase(Locale.ROOT).contains("F") ? "°F"
                        : unit.toUpperCase(Locale.ROOT).contains("K") ? " K" : "°";
                temperature = Math.round(((Number) rawTemperature).doubleValue()) + suffix;
            }

            String condition = humanCondition(state);
            return new WeatherPresentation(temperature, condition, iconKind(state));
        }

        private static String stringValue(Object value, String fallback) {
            return value instanceof String && !((String) value).trim().isEmpty()
                    ? ((String) value).trim() : fallback;
        }

        private static String humanCondition(String state) {
            switch (state) {
                case "clear-night": return "Clear night";
                case "partlycloudy": return "Partly cloudy";
                case "mostlycloudy": return "Mostly cloudy";
                case "pouring": return "Heavy rain";
                case "rainy": return "Rain";
                case "snowy": return "Snow";
                case "lightning-rainy": return "Thunderstorms";
                case "snowy-rainy": return "Sleet";
                case "windy-variant": return "Breezy";
                case "exceptional": return "Unusual conditions";
                default:
                    String words = state.replace('_', ' ').replace('-', ' ');
                    if (words.isEmpty()) return "Weather";
                    return Character.toUpperCase(words.charAt(0)) + words.substring(1);
            }
        }

        private static String iconKind(String state) {
            if (state.contains("lightning")) return "storm";
            if (state.contains("snow")) return "snow";
            if (state.contains("hail")) return "hail";
            if (state.contains("rain") || state.contains("pour")) return "rain";
            if (state.contains("fog")) return "fog";
            if (state.contains("wind")) return "wind";
            if (state.contains("partly") || state.contains("mostly")) return "partly";
            if (state.contains("cloud")) return "cloud";
            if (state.contains("night")) return "moon";
            if (state.contains("sunny") || state.contains("clear")) return "sun";
            return "cloud";
        }
    }

    /** Native Android card. Its touch-through behavior is set by OverlaySpec. */
    private static final class ClockWeatherView extends LinearLayout {
        private final Handler handler = new Handler(Looper.getMainLooper());
        private final TextView timeText;
        private final TextView dateText;
        private final TextView temperatureText;
        private final TextView conditionText;
        private final WeatherGlyph weatherGlyph;
        private final View divider;
        private final View weatherColumn;
        private final LinearLayout.LayoutParams dividerParams;
        private final LinearLayout.LayoutParams weatherColumnParams;
        private volatile AppearanceSettings currentSettings = AppearanceSettings.defaults();
        private volatile WeatherPresentation currentWeather = WeatherPresentation.notConfigured();
        private volatile me.jxl.kiosk.plugins.KsTheme theme;

        private final Runnable clockTick = new Runnable() {
            @Override public void run() {
                updateClock();
                handler.postDelayed(this, 15_000L);
            }
        };

        ClockWeatherView(Context context, me.jxl.kiosk.plugins.KsTheme theme) {
            super(context);
            this.theme = theme;
            setOrientation(HORIZONTAL);
            setGravity(Gravity.CENTER_VERTICAL);
            setClipToOutline(true);
            setElevation(0f);

            timeText = new TextView(context);
            timeText.setSingleLine(true);
            timeText.setIncludeFontPadding(false);

            dateText = new TextView(context);
            dateText.setSingleLine(true);
            dateText.setIncludeFontPadding(false);

            LinearLayout clockColumn = new LinearLayout(context);
            clockColumn.setOrientation(VERTICAL);
            clockColumn.setGravity(Gravity.CENTER_VERTICAL);
            clockColumn.addView(timeText, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
            LayoutParams dateParams = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            dateParams.topMargin = dp(5);
            clockColumn.addView(dateText, dateParams);
            addView(clockColumn, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

            divider = new View(context);
            dividerParams = new LayoutParams(dp(1), dp(50));
            addView(divider, dividerParams);

            LinearLayout weatherRow = new LinearLayout(context);
            weatherRow.setOrientation(HORIZONTAL);
            weatherRow.setGravity(Gravity.CENTER_VERTICAL);

            weatherGlyph = new WeatherGlyph(context);
            LayoutParams glyphParams = new LayoutParams(dp(43), dp(43));
            glyphParams.rightMargin = dp(12);
            weatherRow.addView(weatherGlyph, glyphParams);

            LinearLayout weatherTextColumn = new LinearLayout(context);
            weatherTextColumn.setOrientation(VERTICAL);
            weatherTextColumn.setGravity(Gravity.CENTER_VERTICAL);

            temperatureText = new TextView(context);
            temperatureText.setSingleLine(true);
            temperatureText.setIncludeFontPadding(false);
            weatherTextColumn.addView(temperatureText,
                    new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));

            conditionText = new TextView(context);
            conditionText.setMaxLines(1);
            conditionText.setIncludeFontPadding(false);
            LayoutParams conditionParams = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            conditionParams.topMargin = dp(4);
            weatherTextColumn.addView(conditionText, conditionParams);

            weatherRow.addView(weatherTextColumn,
                    new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
            weatherColumn = weatherRow;
            weatherColumnParams = new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT);
            addView(weatherRow, weatherColumnParams);

            updateClock();
            handler.postDelayed(clockTick, 15_000L);
        }

        void setTheme(me.jxl.kiosk.plugins.KsTheme theme) {
            this.theme = theme;
            setDisplay(currentSettings, currentWeather);
        }

        void setDisplay(AppearanceSettings settings, WeatherPresentation weather) {
            if (settings == null) settings = AppearanceSettings.defaults();
            currentSettings = settings;
            if (weather != null) currentWeather = weather;
            Runnable update = () -> {
                AppearanceSettings s = currentSettings;
                WeatherPresentation w = currentWeather;

                setPadding(dp(s.horizontalPaddingDp), dp(s.verticalPaddingDp),
                        dp(s.horizontalPaddingDp), dp(s.verticalPaddingDp));

                timeText.setTextSize(s.clockSizeSp);
                timeText.setTextColor(parseHexColor(s.clockColor, Color.WHITE));
                timeText.setTypeface(typefaceFor(s.fontFamily, s.clockFontWeight));

                dateText.setVisibility(s.showDate ? VISIBLE : GONE);
                dateText.setTextSize(s.dateSizeSp);
                dateText.setTextColor(parseHexColor(s.dateColor, 0xFFE7ECEF));
                dateText.setTypeface(typefaceFor(s.fontFamily, s.dateFontWeight));

                temperatureText.setTextSize(s.temperatureSizeSp);
                temperatureText.setTextColor(parseHexColor(s.temperatureColor, Color.WHITE));
                temperatureText.setTypeface(typefaceFor(s.fontFamily, s.temperatureFontWeight));

                conditionText.setTextSize(s.conditionSizeSp);
                conditionText.setTextColor(parseHexColor(s.conditionColor, 0xFFE7ECEF));
                conditionText.setTypeface(typefaceFor(s.fontFamily, s.conditionFontWeight));

                LayoutParams glyphParams = (LayoutParams) weatherGlyph.getLayoutParams();
                glyphParams.width = dp(s.weatherIconSizeDp);
                glyphParams.height = dp(s.weatherIconSizeDp);
                glyphParams.rightMargin = dp(s.weatherIconTextSpacingDp);
                weatherGlyph.setLayoutParams(glyphParams);
                weatherGlyph.setTintColor(parseHexColor(s.weatherIconColor, Color.WHITE));

                LayoutParams dividerLayout = (LayoutParams) divider.getLayoutParams();
                if ("None".equals(s.separatorStyle)) {
                    divider.setVisibility(GONE);
                    dividerLayout.width = 0;
                    dividerLayout.height = 0;
                    dividerLayout.leftMargin = 0;
                    dividerLayout.rightMargin = 0;
                    weatherColumnParams.leftMargin = dp(s.clockWeatherSpacingDp);
                } else {
                    divider.setVisibility(VISIBLE);
                    dividerLayout.width = dp(s.separatorThicknessDp);
                    dividerLayout.height = dp(s.separatorHeightDp);
                    dividerLayout.leftMargin = dp(s.clockWeatherSpacingDp);
                    dividerLayout.rightMargin = dp(s.clockWeatherSpacingDp);
                    weatherColumnParams.leftMargin = 0;
                    int separatorColor = withOpacity(
                            parseHexColor(s.separatorColor, Color.WHITE), s.separatorOpacity);
                    if ("Accent bar".equals(s.separatorStyle)) {
                        GradientDrawable accent = new GradientDrawable();
                        accent.setShape(GradientDrawable.RECTANGLE);
                        accent.setColor(separatorColor);
                        accent.setCornerRadius(dp(Math.max(1, s.separatorThicknessDp) / 2f));
                        divider.setBackground(accent);
                    } else {
                        divider.setBackgroundColor(separatorColor);
                    }
                }
                divider.setLayoutParams(dividerLayout);
                weatherColumn.setLayoutParams(weatherColumnParams);

                GradientDrawable background = new GradientDrawable();
                background.setColor(withOpacity(
                        parseHexColor(s.backgroundColor, Color.BLACK), s.backgroundOpacity));
                background.setCornerRadius(dp(s.cornerRadiusDp));
                if (s.borderEnabled) {
                    background.setStroke(dp(s.borderWidthDp), withOpacity(
                            parseHexColor(s.borderColor, Color.WHITE), s.borderOpacity));
                } else {
                    background.setStroke(0, Color.TRANSPARENT);
                }
                setBackground(background);

                if (w != null) {
                    temperatureText.setText(w.temperature);
                    conditionText.setText(w.condition);
                    weatherGlyph.setKind(w.iconKind);
                }
                requestLayout();
            };
            if (Looper.myLooper() == Looper.getMainLooper()) update.run();
            else post(update);
        }

        private Typeface typefaceFor(String family, String weight) {
            int numericWeight = fontWeightValue(weight);
            if ("Kiosk Satellite".equals(family) && theme != null) {
                try {
                    return theme.typeface(numericWeight);
                } catch (RuntimeException ignored) {
                    // Fall back to Android's built-in sans-serif typeface.
                }
            }

            String familyName;
            if ("Serif".equals(family)) familyName = "serif";
            else if ("Monospace".equals(family)) familyName = "monospace";
            else if ("Sans-serif Condensed".equals(family)) familyName = "sans-serif-condensed";
            else familyName = "sans-serif";

            if ("Sans-serif".equals(family) && "Light".equals(weight)) {
                return Typeface.create("sans-serif-light", Typeface.NORMAL);
            }
            if ("Sans-serif".equals(family) && "Medium".equals(weight)) {
                return Typeface.create("sans-serif-medium", Typeface.NORMAL);
            }
            int style = ("Bold".equals(weight) || "Medium".equals(weight))
                    ? Typeface.BOLD : Typeface.NORMAL;
            return Typeface.create(familyName, style);
        }

        private static int fontWeightValue(String weight) {
            if ("Light".equals(weight)) return 300;
            if ("Medium".equals(weight)) return 500;
            if ("Bold".equals(weight)) return 700;
            return 400;
        }

        private void updateClock() {
            boolean use24Hour = DateFormat.is24HourFormat(getContext());
            SimpleDateFormat timeFormat = new SimpleDateFormat(use24Hour ? "HH:mm" : "h:mm",
                    Locale.getDefault());
            SimpleDateFormat dateFormat = new SimpleDateFormat("EEEE, d MMMM", Locale.getDefault());
            Date now = new Date();
            timeText.setText(timeFormat.format(now));
            dateText.setText(dateFormat.format(now));
        }

        void stopClock() {
            handler.removeCallbacks(clockTick);
        }

        @Override protected void onDetachedFromWindow() {
            handler.removeCallbacks(clockTick);
            super.onDetachedFromWindow();
        }

        private int dp(float value) {
            return Math.round(value * getResources().getDisplayMetrics().density);
        }
    }

    /** Minimal monochrome weather glyphs, drawn locally with Canvas (no image/network dependency). */
    private static final class WeatherGlyph extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private String kind = "cloud";

        WeatherGlyph(Context context) {
            super(context);
            paint.setColor(Color.WHITE);
            paint.setStrokeWidth(dp(2.2f));
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setStyle(Paint.Style.STROKE);
        }

        void setKind(String value) {
            kind = value == null ? "cloud" : value;
            invalidate();
        }

        void setTintColor(int color) {
            paint.setColor(color);
            invalidate();
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float sx = getWidth() / 48f;
            float sy = getHeight() / 48f;
            canvas.save();
            canvas.scale(sx, sy);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2.3f);

            switch (kind) {
                case "sun":
                    drawSun(canvas, 24, 24, 9);
                    break;
                case "moon":
                    drawMoon(canvas);
                    break;
                case "partly":
                    drawSun(canvas, 30, 16, 7);
                    drawCloud(canvas, 5, 18, 37, 39);
                    break;
                case "rain":
                    drawCloud(canvas, 5, 8, 43, 30);
                    drawRain(canvas, false);
                    break;
                case "snow":
                    drawCloud(canvas, 5, 8, 43, 30);
                    drawSnow(canvas);
                    break;
                case "storm":
                    drawCloud(canvas, 5, 7, 43, 29);
                    paint.setStyle(Paint.Style.FILL);
                    Path bolt = new Path();
                    bolt.moveTo(25, 25); bolt.lineTo(18, 37); bolt.lineTo(25, 37);
                    bolt.lineTo(21, 46); bolt.lineTo(33, 32); bolt.lineTo(26, 32);
                    bolt.close();
                    canvas.drawPath(bolt, paint);
                    break;
                case "wind":
                    drawWind(canvas);
                    break;
                case "fog":
                    drawCloud(canvas, 5, 5, 43, 27);
                    drawFog(canvas);
                    break;
                case "hail":
                    drawCloud(canvas, 5, 7, 43, 29);
                    paint.setStyle(Paint.Style.FILL);
                    canvas.drawCircle(15, 38, 2.2f, paint);
                    canvas.drawCircle(25, 42, 2.2f, paint);
                    canvas.drawCircle(35, 37, 2.2f, paint);
                    break;
                default:
                    drawCloud(canvas, 5, 8, 43, 37);
                    break;
            }
            canvas.restore();
        }

        private void drawSun(Canvas canvas, float cx, float cy, float r) {
            paint.setStyle(Paint.Style.STROKE);
            canvas.drawCircle(cx, cy, r, paint);
            for (int i = 0; i < 8; i++) {
                double angle = Math.PI * i / 4.0;
                float x1 = cx + (float) Math.cos(angle) * (r + 4);
                float y1 = cy + (float) Math.sin(angle) * (r + 4);
                float x2 = cx + (float) Math.cos(angle) * (r + 8);
                float y2 = cy + (float) Math.sin(angle) * (r + 8);
                canvas.drawLine(x1, y1, x2, y2, paint);
            }
        }

        private void drawMoon(Canvas canvas) {
            paint.setStyle(Paint.Style.STROKE);
            Path moon = new Path();
            moon.moveTo(30, 7);
            moon.cubicTo(12, 5, 8, 28, 20, 38);
            moon.cubicTo(29, 45, 41, 38, 43, 28);
            moon.cubicTo(32, 32, 22, 20, 30, 7);
            canvas.drawPath(moon, paint);
        }

        private void drawCloud(Canvas canvas, float left, float top, float right, float bottom) {
            Path path = new Path();
            path.moveTo(left + 7, bottom - 2);
            path.cubicTo(left - 1, bottom - 2, left - 1, top + 11, left + 9, top + 10);
            path.cubicTo(left + 11, top + 1, left + 21, top - 1, left + 26, top + 8);
            path.cubicTo(right + 4, top + 4, right + 5, bottom - 3, right - 5, bottom - 3);
            path.close();
            canvas.drawPath(path, paint);
        }

        private void drawRain(Canvas canvas, boolean heavy) {
            canvas.drawLine(15, 34, 12, 40, paint);
            canvas.drawLine(25, 34, 22, 40, paint);
            canvas.drawLine(35, 34, 32, 40, paint);
            if (heavy) {
                canvas.drawLine(20, 41, 17, 47, paint);
                canvas.drawLine(31, 41, 28, 47, paint);
            }
        }

        private void drawSnow(Canvas canvas) {
            paint.setStyle(Paint.Style.STROKE);
            for (int x : new int[]{15, 25, 35}) {
                canvas.drawLine(x - 3, 38, x + 3, 44, paint);
                canvas.drawLine(x - 3, 44, x + 3, 38, paint);
                canvas.drawLine(x, 36, x, 46, paint);
            }
        }

        private void drawWind(Canvas canvas) {
            canvas.drawArc(new RectF(6, 8, 42, 25), 185, 155, false, paint);
            canvas.drawArc(new RectF(3, 18, 37, 35), 185, 160, false, paint);
            canvas.drawArc(new RectF(11, 29, 43, 45), 190, 150, false, paint);
        }

        private void drawFog(Canvas canvas) {
            canvas.drawLine(7, 32, 41, 32, paint);
            canvas.drawLine(11, 38, 37, 38, paint);
            canvas.drawLine(15, 44, 33, 44, paint);
        }

        private int dp(float value) {
            return Math.round(value * getResources().getDisplayMetrics().density);
        }
    }
}
