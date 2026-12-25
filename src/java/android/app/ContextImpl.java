package android.app;

import com.android.server.AtlUiModeManagerService;
import android.accounts.AccountManager;
import android.annotation.Nullable;
import android.app.admin.DevicePolicyManager;
import android.app.job.JobScheduler;
import android.app.role.RoleManager;
import android.app.usage.UsageStatsManager;
import android.appwidget.AppWidgetManager;
import android.atl.AtlBroadcasts;
import android.atl.AtlContentProviders;
import android.atl.AtlContentResolver;
import android.atl.AtlDocumentPicker;
import android.atl.AtlHomeAccess;
import android.atl.AtlLoadedApp;
import android.atl.AtlLoadedAppManager;
import android.atl.AtlPackageInstaller;
import android.atl.AtlPowerDialog;
import android.atl.AtlScreenCapture;
import android.atl.AtlServiceAccess;
import android.atl.AtlSystemActivities;
import android.atl.AtlTizenApps;
import android.atl.annotation.Export;
import android.bluetooth.BluetoothManager;
import android.compat.annotation.UnsupportedAppUsage;
import android.content.ActivityNotFoundException;
import android.content.AttributionSource;
import android.content.BroadcastReceiver;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.ContentProvider;
import android.content.ContentResolver;
import android.content.Context;
import android.content.ContextParams;
import android.content.ContextWrapper;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.IntentSender;
import android.content.RestrictionsManager;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.ApplicationInfo;
import android.content.pm.LauncherApps;
import android.content.pm.PackageManager;
import android.content.pm.ShortcutManager;
import android.content.pm.verify.domain.DomainVerificationManager;
import android.content.res.AssetManager;
import android.content.res.CompatibilityInfo;
import android.content.res.Configuration;
import android.content.res.Resources;
import android.database.DatabaseErrorHandler;
import android.database.sqlite.SQLiteDatabase;
import android.graphics.Bitmap;
import android.graphics.Rect;
import android.graphics.drawable.Drawable;
import android.hardware.ConsumerIrManager;
import android.hardware.SensorManager;
import android.hardware.biometrics.BiometricManager;
import android.hardware.camera2.CameraManager;
import android.hardware.display.ColorDisplayManager;
import android.hardware.display.DisplayManager;
import android.hardware.display.DisplayManagerGlobal;
import android.hardware.fingerprint.FingerprintManager;
import android.hardware.input.InputManager;
import android.hardware.usb.UsbManager;
import android.location.ILocationManager;
import android.location.LocationManager;
import android.media.AudioManager;
import android.media.MediaRouter;
import android.media.projection.MediaProjectionManager;
import android.media.MediaCommunicationManager;
import android.media.session.MediaSessionManager;
import android.media.tv.TvInputManager;
import android.net.ConnectivityManager;
import android.net.Uri;
import android.net.nsd.NsdManager;
import android.net.wifi.WifiManager;
import android.os.BatteryManager;
import android.os.Binder;
import android.os.Build;
import android.os.Bundle;
import android.os.DropBoxManager;
import android.os.Environment;
import android.os.FileUtils;
import android.os.Handler;
import android.os.HandlerExecutor;
import android.os.IBinder;
import android.os.LocaleList;
import android.os.Looper;
import android.os.IPowerManager;
import android.os.IThermalService;
import android.os.PowerManager;
import android.os.Process;
import android.os.ServiceManager;
import android.os.SingleVibratorManager;
import android.os.SystemClock;
import android.os.UserHandle;
import android.os.UserManager;
import android.os.Vibrator;
import android.os.VibratorManager;
import android.os.storage.StorageManager;
import android.print.PrintManager;
import android.provider.FontsContract;
import android.system.ErrnoException;
import android.system.Os;
import android.system.OsConstants;
import android.telecom.TelecomManager;
import android.telephony.SubscriptionManager;
import android.telephony.TelephonyManager;
import android.text.TextUtils;
import android.util.AndroidRuntimeException;
import android.util.Log;
import android.util.Slog;
import android.view.Display;
import android.view.DisplayAdjustments;
import android.view.DisplayInfo;
import android.view.LayoutInflater;
import android.view.WindowManager;
import android.view.WindowManagerImpl;
import android.view.accessibility.AccessibilityManager;
import android.view.accessibility.CaptioningManager;
import android.view.autofill.AutofillManager;
import android.view.inputmethod.InputMethodManager;
import android.view.textclassifier.TextClassificationManager;
import android.view.textservice.TextServicesManager;
import android.window.WindowContext;
import android.window.WindowTokenClient;
import com.android.internal.app.IAppOpsService;
import com.android.internal.policy.PhoneLayoutInflater;
import com.android.server.appwidget.AtlAppWidgetService;
import com.android.server.pm.verify.domain.AtlDomainVerificationService;
import com.android.server.restrictions.AtlRestrictionsManagerService;
import com.android.server.tv.AtlTvInputManagerService;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileNotFoundException;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executor;

public final class ContextImpl extends Context {
	public static PackageManager package_manager;
	public static Configuration sys_config;

	private static Vibrator vibrator;

	private static boolean legacy_external_files;

	static {
		sys_config = new Configuration();
		sys_config.setToDefaults();
		String locale_tag = System.getProperty("atltv.locale");
		LocaleList locales = new LocaleList(locale_tag == null || locale_tag.isEmpty() ? new Locale("en", "US") : Locale.forLanguageTag(locale_tag));
		LocaleList.setDefault(locales);
		sys_config.setLocales(locales);
		native_updateConfig(sys_config);
		AtlUiModeManagerService.restore(sys_config);
		setWindowBounds(sys_config);
		ResourcesManager.getInstance().applyConfigurationToResources(sys_config, CompatibilityInfo.DEFAULT_COMPATIBILITY_INFO);
		AtlLoadedApp primary_application = AtlLoadedApp.getPrimaryApplication();

		ApplicationInfo application_info = primary_application.pkg.applicationInfo;
		application_info.dataDir = Environment.getExternalStorageDirectory().getAbsolutePath();
		application_info.credentialProtectedDataDir = application_info.dataDir;
		application_info.deviceProtectedDataDir = application_info.dataDir + "/user_de";
		String library_dir = System.getProperty("atl.app.library.dir");
		if (library_dir == null) {
			// Fall back to an empty directory when the host provides no extracted library folder.
			File empty_dir = new File(Environment.getExternalStorageDirectory(), "lib");
			empty_dir.mkdirs();
			library_dir = empty_dir.getAbsolutePath();
		}
		application_info.nativeLibraryDir = library_dir;
		File appExternalDir = new File(Environment.getExternalStorageDirectory(), "Android/data/" + primary_application.pkg.packageName);
		legacy_external_files = !appExternalDir.exists() && new File(Environment.getExternalStorageDirectory(), "files").isDirectory();
		if (!legacy_external_files)
			appExternalDir.mkdirs();
		package_manager = new PackageManager();
	}

	private static native void native_updateConfig(Configuration config);

	private static void setWindowBounds(Configuration config) {
		DisplayInfo info = DisplayManagerGlobal.getInstance().getDisplayInfo(Display.DEFAULT_DISPLAY);
		Rect display = new Rect(0, 0, info.logicalWidth, info.logicalHeight);
		config.windowConfiguration.setBounds(display);
		config.windowConfiguration.setAppBounds(display);
		config.windowConfiguration.setMaxBounds(display);
		config.windowConfiguration.setWindowingMode(WindowConfiguration.WINDOWING_MODE_FULLSCREEN);
		config.windowConfiguration.setDisplayWindowingMode(WindowConfiguration.WINDOWING_MODE_FULLSCREEN);
	}

	@Export
	static Application createApplication() throws Exception {
		Process.setStartTimes(SystemClock.elapsedRealtime(), SystemClock.uptimeMillis());
		AtlLoadedApp app = AtlLoadedApp.getPrimaryApplication();
		ActivityThread.bindApplication(app.pkg.applicationInfo);
		Application application = app.getApplication();
		FontsContract.setApplicationContextForResources(application);
		return application;
	}

	private static final int ATL_FLAG_NO_CODE = 0x00000001;
	private static final int ATL_FLAG_RESTRICTED = 0x00000002;
	private static final int ATL_FLAG_PROTECTED_STORAGE = 0x00000004;
	private static final String TAG = "ContextImpl";
	private final Resources resources;
	private final AtlLoadedApp atl_loaded_app;
	/**
	 * While not being part of the official Android API, some applications use it to reset/reload the theme in the context.
	 */
	@UnsupportedAppUsage
	private Resources.Theme mTheme;
	/**
	 * While not being part of the official Android API, some application use it to get the theme resource ID.
	 */
	@UnsupportedAppUsage
	private int mThemeResource;

	private File data_dir = null;
	private File prefs_dir = null;
	private File files_dir = null;
	private File obb_dir = null;
	private File cache_dir = null;
	private File nobackup_dir = null;
	private final ConcurrentHashMap<String, Object[]> services = new ConcurrentHashMap<>();
	private Context outer_context = this;
	private IBinder token;
	private Display display;

	private static final int CONTEXT_TYPE_NON_UI = 0;
	private static final int CONTEXT_TYPE_DISPLAY_CONTEXT = 1;
	private static final int CONTEXT_TYPE_ACTIVITY = 2;
	private static final int CONTEXT_TYPE_WINDOW_CONTEXT = 3;

	private final int atl_flags;
	private final ContextParams params;
	private final AttributionSource attributionSource;
	private final UserHandle user;
	private final ContentResolver contentResolver;
	private int contextType = CONTEXT_TYPE_NON_UI;
	private boolean configurationBased;

	public ContextImpl(Resources resources, AtlLoadedApp loadedApp, Resources.Theme theme) {
		this(resources, loadedApp, 0);
		getTheme().setTo(theme);
	}

	public ContextImpl(Resources resources, AtlLoadedApp loadedApp, int themeResource) {
		this(null, resources, loadedApp, themeResource, 0, ContextParams.EMPTY, null);
	}

	private ContextImpl(@Nullable ContextImpl container, Resources resources, AtlLoadedApp loadedApp, int themeResource, int flags, ContextParams params, @Nullable UserHandle user) {
		this.resources = resources;
		this.atl_loaded_app = loadedApp;
		mThemeResource = themeResource;
		this.atl_flags = flags;
		this.params = params;
		this.user = user != null ? user : Process.myUserHandle();
		attributionSource = new AttributionSource(Process.myUid(), loadedApp.pkg.packageName, params.getAttributionTag(), params.getRenouncedPermissions(), params.getNextAttributionSource());
		contentResolver = new AtlContentResolver(this);
		if (container != null) {
			token = container.token;
			display = container.display;
			contextType = container.contextType;
			configurationBased = container.configurationBased;
		}
	}

	private ContextImpl derive(Resources resources, int flags, ContextParams params, UserHandle user) {
		return new ContextImpl(this, resources, atl_loaded_app, 0, flags, params, user);
	}

	/** Gives the app of the base context. */
	public static AtlLoadedApp appOf(Context context) {
		while (context instanceof ContextWrapper)
			context = ((ContextWrapper)context).getBaseContext();
		return context instanceof ContextImpl ? ((ContextImpl)context).atl_loaded_app : AtlLoadedApp.getPrimaryApplication();
	}

	/** The app in this process that has the service. A service of another app of the TV cannot run here. */
	@Nullable
	private AtlLoadedApp atl_get_intent_target(Intent intent) {
		AtlLoadedApp targetApp;
		String targetPackage = intent.getComponent() != null ? intent.getComponent().getPackageName() : null;
		if (targetPackage != null || (targetPackage = intent.getPackage()) != null) {
			if (targetPackage.equals(this.atl_loaded_app.pkg.packageName)) {
				targetApp = this.atl_loaded_app;
			} else {
				targetApp = AtlLoadedAppManager.getAppFromPackageName(targetPackage);
				if (targetApp != null && targetApp == AtlTizenApps.get(targetPackage))
					return null;
			}
		} else {
			targetApp = this.atl_loaded_app;
		}
		return targetApp;
	}

	@Override
	public ApplicationInfo getApplicationInfo() {
		return atl_loaded_app.pkg.applicationInfo;
	}

	@Override
	public void setTheme(int resId) {
		mThemeResource = resId;
		if (mTheme != null) {
			mTheme.applyStyle(resId, true);
		}
	}

	@Override
	public boolean isRestricted() {
		return (this.atl_flags & ATL_FLAG_RESTRICTED) != 0;
	}

	@Override
	public boolean stopService(Intent intent) {
		AtlLoadedApp targetApp = this.atl_get_intent_target(intent);
		if (targetApp == null) {
			return false;
		}
		return targetApp.stopService(intent);
	}

	@Override
	public Resources.Theme getTheme() {
		if (mTheme == null) {
			mThemeResource = Resources.selectDefaultTheme(mThemeResource,
			                                              getApplicationInfo().targetSdkVersion);
			mTheme = resources.newTheme();
			mTheme.applyStyle(mThemeResource, true);
		}
		return mTheme;
	}

	@Override
	public Object getSystemService(String name) {
		// One lock for each service, because the creation of one service can wait for a thread that asks for another one.
		Object[] holder = services.computeIfAbsent(name, key -> new Object[1]);
		synchronized (holder) {
			if (holder[0] == null)
				holder[0] = createSystemService(name);
			return holder[0];
		}
	}

	private Object createSystemService(String name) {
		switch (name) {
			case "window":
				return new WindowManagerImpl(this);
			case "clipboard":
				try {
					return new ClipboardManager(this, new Handler(getMainLooper()));
				} catch (android.os.ServiceManager.ServiceNotFoundException e) {
					return null;
				}
			case "sensor":
				return new SensorManager();
			case "connectivity":
				return new ConnectivityManager();
			case "keyguard":
				return new KeyguardManager();
			case "phone":
				return new TelephonyManager();
			case "audio":
				return new AudioManager(this);
			case "activity":
				return new ActivityManager(this);
			case "account":
				return AccountManager.get(this);
			case "usb":
				return new UsbManager();
			case "vibrator":
				return (vibrator != null) ? vibrator : (vibrator = new Vibrator());
			case "vibrator_manager":
				return new SingleVibratorManager((Vibrator)getSystemService("vibrator"));
			case "power":
				return new PowerManager(this, IPowerManager.Stub.asInterface(ServiceManager.getService("power")),
					IThermalService.Stub.asInterface(ServiceManager.getService("thermalservice")), new Handler(getMainLooper()));
			case "display":
				return new DisplayManager();
			case "media_router":
				return new MediaRouter(this);
			case "notification":
				return new NotificationManager(this, new Handler(getMainLooper()));
			case "alarm":
				return new AlarmManager(IAlarmManager.Stub.asInterface(ServiceManager.getService(name)), this);
			case "input":
				return InputManager.getInstance();
			case "location":
				return new LocationManager(this, ILocationManager.Stub.asInterface(ServiceManager.getService(name)));
			case "uimode":
				try {
					return new UiModeManager(this);
				} catch (ServiceManager.ServiceNotFoundException e) {
					return null;
				}
			case "input_method":
				return InputMethodManager.forContext(outer_context);
			case "accessibility":
				return AccessibilityManager.getInstance(this);
			case "layout_inflater":
				return new PhoneLayoutInflater(outer_context);
			case "wifi":
				return new WifiManager();
			case "bluetooth":
				return new BluetoothManager();
			case "jobscheduler":
				return new JobScheduler(this);
			case "appops":
				return new AppOpsManager(this, IAppOpsService.Stub.asInterface(ServiceManager.getService(name)));
			case "user":
				return new UserManager();
			case "captioning":
				return new CaptioningManager(this);
			case "statusbar":
				return new StatusBarManager();
			case "camera":
				return new CameraManager();
			case "color_display":
				return new ColorDisplayManager();
			case "search":
				try {
					return new SearchManager(this, new Handler(Looper.getMainLooper()));
				} catch (ServiceManager.ServiceNotFoundException e) {
					return null;
				}
			case "storage":
				return new StorageManager();
			case "batterymanager":
				return new BatteryManager();
			case "servicediscovery":
				return new NsdManager();
			case "download":
				return new DownloadManager(this);
			case "device_policy":
				return new DevicePolicyManager();
			case "dropbox":
				return new DropBoxManager();
			case "textservices":
				try {
					return TextServicesManager.createInstance(this);
				} catch (ServiceManager.ServiceNotFoundException e) {
					return null;
				}
			case "wallpaper":
				// The device has no wallpaper.
				return DisabledWallpaperManager.getInstance();
			case "shortcut":
				return new ShortcutManager();
			case "print":
				return new PrintManager();
			case "tv_input":
				return new TvInputManager(AtlTvInputManagerService.getInstance(), UserHandle.myUserId());
			case "usagestats":
				return new UsageStatsManager();
			case "media_projection":
				return new MediaProjectionManager(this);
			case "appwidget":
				return new AppWidgetManager(this, new AtlAppWidgetService());
			case "autofill":
				return new AutofillManager(this, null);
			case "launcherapps":
				return new LauncherApps(this);
			case "role":
				return new RoleManager(this);
			case "restrictions":
				return new RestrictionsManager(this, new AtlRestrictionsManagerService());
			case "domain_verification":
				return new DomainVerificationManager(this, new AtlDomainVerificationService());
			case "fingerprint":
				return new FingerprintManager();
			case "biometric":
				return new BiometricManager();
			case "media_session":
				return new MediaSessionManager(this);
			case "media_communication":
				return new MediaCommunicationManager(this);
			case "consumer_ir":
				return new ConsumerIrManager();
			case "telecom":
				return new TelecomManager();
			case "telephony_subscription_service":
				return new SubscriptionManager();
			case "textclassification":
				return new TextClassificationManager(this);
			case "content_capture":
			case "translation":
				return null;
			default:
				Slog.e(TAG, "!!!!!!! getSystemService: case >" + name + "< is not implemented yet");
				return null;
		}
	}

	private static final Set<ServiceConnection> serviceConnections = Collections.synchronizedSet(Collections.newSetFromMap(new IdentityHashMap<>()));
	private static final HashMap<Class<?>, String> SYSTEM_SERVICE_NAMES = new HashMap<Class<?>, String>();
	static {
		SYSTEM_SERVICE_NAMES.put(WindowManager.class, "window");
		SYSTEM_SERVICE_NAMES.put(ClipboardManager.class, "clipboard");
		SYSTEM_SERVICE_NAMES.put(SensorManager.class, "sensor");
		SYSTEM_SERVICE_NAMES.put(ConnectivityManager.class, "connectivity");
		SYSTEM_SERVICE_NAMES.put(KeyguardManager.class, "keyguard");
		SYSTEM_SERVICE_NAMES.put(TelephonyManager.class, "phone");
		SYSTEM_SERVICE_NAMES.put(AudioManager.class, "audio");
		SYSTEM_SERVICE_NAMES.put(ActivityManager.class, "activity");
		SYSTEM_SERVICE_NAMES.put(AccountManager.class, "account");
		SYSTEM_SERVICE_NAMES.put(UsbManager.class, "usb");
		SYSTEM_SERVICE_NAMES.put(Vibrator.class, "vibrator");
		SYSTEM_SERVICE_NAMES.put(VibratorManager.class, "vibrator_manager");
		SYSTEM_SERVICE_NAMES.put(PowerManager.class, "power");
		SYSTEM_SERVICE_NAMES.put(DisplayManager.class, "display");
		SYSTEM_SERVICE_NAMES.put(MediaRouter.class, "media_router");
		SYSTEM_SERVICE_NAMES.put(NotificationManager.class, "notification");
		SYSTEM_SERVICE_NAMES.put(AlarmManager.class, "alarm");
		SYSTEM_SERVICE_NAMES.put(InputManager.class, "input");
		SYSTEM_SERVICE_NAMES.put(LocationManager.class, "location");
		SYSTEM_SERVICE_NAMES.put(UiModeManager.class, "uimode");
		SYSTEM_SERVICE_NAMES.put(InputMethodManager.class, "input_method");
		SYSTEM_SERVICE_NAMES.put(AccessibilityManager.class, "accessibility");
		SYSTEM_SERVICE_NAMES.put(LayoutInflater.class, "layout_inflater");
		SYSTEM_SERVICE_NAMES.put(WifiManager.class, "wifi");
		SYSTEM_SERVICE_NAMES.put(BluetoothManager.class, "bluetooth");
		SYSTEM_SERVICE_NAMES.put(JobScheduler.class, "jobscheduler");
		SYSTEM_SERVICE_NAMES.put(AppOpsManager.class, "appops");
		SYSTEM_SERVICE_NAMES.put(UserManager.class, "user");
		SYSTEM_SERVICE_NAMES.put(CaptioningManager.class, "captioning");
		SYSTEM_SERVICE_NAMES.put(StatusBarManager.class, "statusbar");
		SYSTEM_SERVICE_NAMES.put(CameraManager.class, "camera");
		SYSTEM_SERVICE_NAMES.put(ColorDisplayManager.class, "color_display");
		SYSTEM_SERVICE_NAMES.put(SearchManager.class, "search");
		SYSTEM_SERVICE_NAMES.put(StorageManager.class, "storage");
		SYSTEM_SERVICE_NAMES.put(BatteryManager.class, "batterymanager");
		SYSTEM_SERVICE_NAMES.put(NsdManager.class, "servicediscovery");
		SYSTEM_SERVICE_NAMES.put(DownloadManager.class, "download");
		SYSTEM_SERVICE_NAMES.put(DevicePolicyManager.class, "device_policy");
		SYSTEM_SERVICE_NAMES.put(DropBoxManager.class, "dropbox");
		SYSTEM_SERVICE_NAMES.put(TextServicesManager.class, "textservices");
		SYSTEM_SERVICE_NAMES.put(WallpaperManager.class, "wallpaper");
		SYSTEM_SERVICE_NAMES.put(ShortcutManager.class, "shortcut");
		SYSTEM_SERVICE_NAMES.put(PrintManager.class, "print");
		SYSTEM_SERVICE_NAMES.put(TvInputManager.class, "tv_input");
		SYSTEM_SERVICE_NAMES.put(UsageStatsManager.class, "usagestats");
		SYSTEM_SERVICE_NAMES.put(MediaProjectionManager.class, "media_projection");
		SYSTEM_SERVICE_NAMES.put(AppWidgetManager.class, "appwidget");
		SYSTEM_SERVICE_NAMES.put(AutofillManager.class, "autofill");
		SYSTEM_SERVICE_NAMES.put(LauncherApps.class, "launcherapps");
		SYSTEM_SERVICE_NAMES.put(RoleManager.class, "role");
		SYSTEM_SERVICE_NAMES.put(RestrictionsManager.class, "restrictions");
		SYSTEM_SERVICE_NAMES.put(DomainVerificationManager.class, "domain_verification");
		SYSTEM_SERVICE_NAMES.put(FingerprintManager.class, "fingerprint");
		SYSTEM_SERVICE_NAMES.put(BiometricManager.class, "biometric");
		SYSTEM_SERVICE_NAMES.put(MediaSessionManager.class, "media_session");
		SYSTEM_SERVICE_NAMES.put(MediaCommunicationManager.class, "media_communication");
		SYSTEM_SERVICE_NAMES.put(ConsumerIrManager.class, "consumer_ir");
		SYSTEM_SERVICE_NAMES.put(TelecomManager.class, "telecom");
		SYSTEM_SERVICE_NAMES.put(SubscriptionManager.class, "telephony_subscription_service");
		SYSTEM_SERVICE_NAMES.put(TextClassificationManager.class, "textclassification");
	}

	@Override
	public String getSystemServiceName(Class<?> serviceClass) {
		return SYSTEM_SERVICE_NAMES.get(serviceClass);
	}

	@Override
	public Resources getResources() {
		return resources;
	}

	@Override
	public ClassLoader getClassLoader() {
		if ((this.atl_flags & ATL_FLAG_NO_CODE) != 0) {
			return null;
		}
		return this.atl_loaded_app.class_loader;
	}

	@Override
	public ComponentName startService(Intent intent) {
		AtlLoadedApp targetApp = this.atl_get_intent_target(intent);
		return targetApp == null ? null : targetApp.startOrBindService(intent, null, 0);
	}

	@Override
	public boolean bindService(Intent service, int flags, Executor executor, ServiceConnection conn) {
		// Android also accepts the unbind of a connection that found no service.
		serviceConnections.add(conn);
		AtlLoadedApp targetApp = this.atl_get_intent_target(service);
		return targetApp != null && targetApp.startOrBindService(service, conn, flags, executor) != null;
	}

	@Override
	public boolean bindService(Intent intent, ServiceConnection serviceConnection, int flags) {
		return bindService(intent, flags, null, serviceConnection);
	}

	@Override
	public void unbindService(ServiceConnection serviceConnection) {
		if (!serviceConnections.remove(serviceConnection))
			throw new IllegalArgumentException("Service not registered: " + serviceConnection);
		AtlLoadedApp.unbindService(serviceConnection);
	}

	// The TV opens its own settings for each settings action, as the Settings app of Android TV.
	public static boolean isSettingsIntent(Intent intent) {
		return intent.getAction() != null && intent.getAction().startsWith("android.settings.");
	}

	// AOSP gives a web intent only to browsers and to apps that the user approved for the domain.
	public static boolean isWebIntent(Intent intent) {
		Uri data = intent.getData();
		return Intent.ACTION_VIEW.equals(intent.getAction()) && data != null
		    && ("http".equals(data.getScheme()) || "https".equals(data.getScheme()))
		    && !TextUtils.isEmpty(data.getHost());
	}

	@Override
	public void startActivity(Intent intent) {
		startActivity(intent, null);
	}

	@Override
	public void startActivity(Intent intent, Bundle options) {
		Slog.i(TAG, "startActivity(" + intent + ") called");
		int targetSdkVersion = getApplicationInfo().targetSdkVersion;
		if ((intent.getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK) == 0
		    && (targetSdkVersion < Build.VERSION_CODES.N || targetSdkVersion >= Build.VERSION_CODES.P))
			throw new AndroidRuntimeException("Calling startActivity() from outside of an Activity "
			    + " context requires the FLAG_ACTIVITY_NEW_TASK flag."
			    + " Is this really what you want?");
		ActivityThread.currentActivityThread().getInstrumentation().execStartActivity(this, null, null, (Activity)null, intent, -1, options);
	}

	void atlStartActivity(Intent intent, Bundle options) {
		final ActivityOptions launchOptions = options != null ? new ActivityOptions(options) : null;
		if (intent.getAction() != null && intent.getAction().equals("android.intent.action.CHOOSER")) {
			intent = (Intent)intent.getExtras().get("android.intent.extra.INTENT");
		}
		intent = AtlSystemActivities.withoutPackage(intent);
		if (AtlTizenApps.start(intent) || AtlTvInputManagerService.start(intent))
			return;

		String className = null;
		boolean ownPackage = atl_loaded_app.pkg.packageName.equals(intent.getPackage());
		if (AtlScreenCapture.handles(intent)) {
			className = AtlScreenCapture.class.getName();
		} else if (intent.getComponent() != null) {
			// The context of an instrumentation also starts the activities of its target.
			android.content.pm.PackageParser.Package target = AtlLoadedApp.getPrimaryApplication().pkg;
			boolean own = atl_loaded_app.pkg.packageName.equals(intent.getComponent().getPackageName());
			className = Activity.explicitActivityClass(own ? atl_loaded_app.pkg : target, intent.getComponent());
		} else if (ownPackage || (intent.getPackage() == null && !Intent.ACTION_SEND.equals(intent.getAction()) && !isWebIntent(intent))) {
			className = Activity.resolveActivityClass(atl_loaded_app.pkg, intent);
		}
		if (className == null)
			className = AtlSystemActivities.classFor(this, intent);
		if (className == null && !ownPackage) {
			if (intent.getAction() != null && intent.getAction().equals("android.intent.action.SEND")) {
				// the TV has no app that takes a share, so it ends as an empty chooser of Android does
				Slog.i(TAG, "no app takes the share " + intent);
				return;
			} else if (isWebIntent(intent)) {
				Slog.i(TAG, "starting extern activity with intent: " + intent);
				Activity.nativeOpenURI(String.valueOf(intent.getData()));
				return;
			} else if (isSettingsIntent(intent)) {
				// The TV can open its network setup, and each other page opens the settings menu.
				AtlTizenApps.openSettings(intent);
				return;
			}
		}
		if (className == null)
			throw new ActivityNotFoundException("No Activity found to handle " + intent);
		final String className_ = className;
		final Intent intent_ = intent;
		final ActivityRecord[] sequence = ActivityClient.currentSequence();
		if (Looper.myLooper() != Looper.getMainLooper()) {
			new Handler(Looper.getMainLooper()).post(new Runnable() {
				@Override
				public void run() {
					ActivityClient.startActivity(null, intent_, className_, null, -1, ActivityRecord.LAUNCH_SOURCE_TYPE_APPLICATION, launchOptions, sequence);
				}
			});
			return;
		}
		ActivityClient.startActivity(null, intent_, className_, null, -1, ActivityRecord.LAUNCH_SOURCE_TYPE_APPLICATION, launchOptions, sequence);
	}

	@Override
	public Context createPackageContext(String packageName, int flags) throws PackageManager.NameNotFoundException {
		return createPackageContextAsUser(packageName, flags, user);
	}

	@Override
	public Context createPackageContextAsUser(String packageName, int flags, UserHandle user) throws PackageManager.NameNotFoundException {
		int newFlags = 0;
		if ((flags & CONTEXT_RESTRICTED) != 0)
			newFlags |= ATL_FLAG_RESTRICTED;
		if (packageName.equals("system") || packageName.equals("android"))
			return new ContextImpl(this, Resources.getSystem(), AtlLoadedApp.getSystemApplication(), 0, newFlags, params, user);
		if (packageName.equals(atl_loaded_app.pkg.packageName))
			return derive(atl_loaded_app.createConfigurationResources(token, getDisplayId(), null), newFlags | ((flags & CONTEXT_INCLUDE_CODE) == 0 ? atl_flags & ATL_FLAG_NO_CODE : 0), params, user);
		AtlLoadedApp app = AtlLoadedAppManager.getAppFromPackageName(packageName);
		if (app == null)
			throw new PackageManager.NameNotFoundException("Application package " + packageName + " not found");
		if ((flags & CONTEXT_INCLUDE_CODE) == 0 && app != AtlLoadedApp.getPrimaryApplication())
			newFlags |= ATL_FLAG_NO_CODE;
		return new ContextImpl(this, app.createDefaultResources(), app, 0, newFlags, params, user);
	}

	@Override
	public Context createContextAsUser(UserHandle user, int flags) {
		try {
			return createPackageContextAsUser(getPackageName(), flags, user);
		} catch (PackageManager.NameNotFoundException e) {
			throw new IllegalStateException("Own package not found: package=" + getPackageName());
		}
	}

	@Override
	public Context createApplicationContext(ApplicationInfo application, int flags) throws PackageManager.NameNotFoundException {
		return createPackageContext(application.packageName, flags);
	}

	@Override
	public Context createContextForSplit(String splitName) throws PackageManager.NameNotFoundException {
		String[] splits = getApplicationInfo().splitNames;
		if (splits == null || !Arrays.asList(splits).contains(splitName))
			throw new PackageManager.NameNotFoundException(splitName);
		// The resources of the app contain all splits.
		return derive(resources, atl_flags, params, user);
	}

	@Override
	public Context createContext(ContextParams contextParams) {
		return derive(resources, atl_flags, contextParams, user);
	}

	@Override
	public Context createAttributionContext(String attributionTag) {
		return createContext(new ContextParams.Builder(params).setAttributionTag(attributionTag).build());
	}

	@Override
	public Context createConfigurationContext(Configuration overrideConfiguration) {
		if (overrideConfiguration == null)
			throw new IllegalArgumentException("overrideConfiguration must not be null");
		ContextImpl context = derive(atl_loaded_app.createConfigurationResources(token, getDisplayId(), overrideConfiguration), atl_flags, params, user);
		context.configurationBased = true;
		return context;
	}

	@Override
	public Context createDisplayContext(Display display) {
		if (display == null)
			throw new IllegalArgumentException("display must not be null");
		ContextImpl context = derive(atl_loaded_app.createConfigurationResources(token, display.getDisplayId(), null), atl_flags, params, user);
		context.display = display;
		context.contextType = CONTEXT_TYPE_DISPLAY_CONTEXT;
		context.configurationBased = false;
		return context;
	}

	@Override
	public WindowContext createWindowContext(int type, Bundle options) {
		return createWindowContext(getDisplayNoVerify(), type, options);
	}

	@Override
	public WindowContext createWindowContext(Display display, int type, Bundle options) {
		if (display == null)
			throw new IllegalArgumentException("Display must not be null");
		WindowTokenClient windowToken = new WindowTokenClient();
		ContextImpl base = createTokenContext(windowToken, display);
		WindowContext context = new WindowContext(base, type, options);
		base.setOuterContext(context);
		windowToken.attachContext(context);
		context.attachToDisplayArea();
		return context;
	}

	@Override
	public ContextImpl createTokenContext(IBinder token, Display display) {
		if (display == null)
			throw new IllegalArgumentException("Display must not be null");
		ContextImpl context = derive(atl_loaded_app.createTokenResources(token, display.getDisplayId()), atl_flags, params, user);
		context.token = token;
		context.display = display;
		context.contextType = CONTEXT_TYPE_WINDOW_CONTEXT;
		return context;
	}

	static ContextImpl createActivityContext(AtlLoadedApp app, IBinder token, int themeResource) {
		ContextImpl context = new ContextImpl(app.createTokenResources(token, Display.DEFAULT_DISPLAY), app, themeResource);
		context.token = token;
		context.contextType = CONTEXT_TYPE_ACTIVITY;
		return context;
	}

	public void setOuterContext(Context context) {
		outer_context = context;
		if (context.isUiContext() && contextType <= CONTEXT_TYPE_DISPLAY_CONTEXT)
			contextType = CONTEXT_TYPE_WINDOW_CONTEXT;
	}

	@Override
	public boolean isUiContext() {
		return contextType == CONTEXT_TYPE_ACTIVITY || contextType == CONTEXT_TYPE_WINDOW_CONTEXT;
	}

	@Override
	public boolean isConfigurationContext() {
		return isUiContext() || configurationBased;
	}

	@Override
	public IBinder getActivityToken() {
		return contextType == CONTEXT_TYPE_ACTIVITY ? token : null;
	}

	@Override
	public IBinder getWindowContextToken() {
		return contextType == CONTEXT_TYPE_WINDOW_CONTEXT ? token : null;
	}

	@Override
	public Display getDisplay() {
		return getDisplayNoVerify();
	}

	@Override
	public Display getDisplayNoVerify() {
		return display != null ? display : DisplayManagerGlobal.getInstance().getRealDisplay(Display.DEFAULT_DISPLAY);
	}

	@Override
	public int getDisplayId() {
		return display != null ? display.getDisplayId() : Display.DEFAULT_DISPLAY;
	}

	@Override
	public void updateDisplay(int displayId) {
		display = DisplayManagerGlobal.getInstance().getRealDisplay(displayId);
		if (contextType == CONTEXT_TYPE_NON_UI)
			contextType = CONTEXT_TYPE_DISPLAY_CONTEXT;
	}

	@Override
	public DisplayAdjustments getDisplayAdjustments(int displayId) {
		return resources.getDisplayAdjustments();
	}

	@Override
	public boolean isDeviceProtectedStorage() {
		return (this.atl_flags & ATL_FLAG_PROTECTED_STORAGE) != 0;
	}

	@Override
	public boolean isCredentialProtectedStorage() {
		return !isDeviceProtectedStorage();
	}

	@Override
	public Context createDeviceProtectedStorageContext() {
		return derive(resources, atl_flags | ATL_FLAG_PROTECTED_STORAGE, params, user);
	}

	@Override
	public Context createCredentialProtectedStorageContext() {
		return derive(resources, atl_flags & ~ATL_FLAG_PROTECTED_STORAGE, params, user);
	}

	@Override
	public boolean canLoadUnsafeResources() {
		return true;
	}

	@Override
	public int getThemeResId() {
		return mThemeResource;
	}

	private File makeFilename(File base, String name) {
		if (name.indexOf(File.separatorChar) < 0) {
			return new File(base, name);
		}
		throw new IllegalArgumentException(
		    "File " + name + " contains a path separator");
	}

	private File getDataDirFile() {
		if (data_dir == null) {
			data_dir = Environment.getExternalStorageDirectory();
			if (isDeviceProtectedStorage())
				data_dir = new File(data_dir, "user_de");
			data_dir.mkdirs();
		}
		return data_dir;
	}

	@Override
	public File getDataDir() {
		return getDataDirFile();
	}

	@Override
	public File getFilesDir() {
		if (files_dir == null) {
			files_dir = new File(getDataDirFile(), "files");
		}
		if (!files_dir.exists()) {
			if (!files_dir.mkdirs()) {
				if (files_dir.exists()) {
					// spurious failure; probably racing with another process for this app
					return files_dir;
				}
				Slog.w(TAG, "Unable to create files directory " + files_dir.getPath());
				return null;
			}
		}
		return files_dir;
	}

	// Older ATL builds used files/ as the external files folder, so the first call links its entries.
	private boolean linkLegacyExternalFiles() {
		synchronized (ContextImpl.class) {
			if (!legacy_external_files)
				return true;
			final File data = Environment.getExternalStorageDirectory();
			final File appDir = new File(data, "Android/data/" + getPackageName());
			final File tmp = new File(appDir.getPath() + ".tmp");
			final File tmpFiles = new File(tmp, "files");
			final File[] stale = tmpFiles.listFiles();
			if (stale != null) {
				for (File f : stale)
					f.delete();
			}
			final String[] names = new File(data, "files").list();
			if (appDir.exists() || names == null) {
				legacy_external_files = false;
				return true;
			}
			if (!tmpFiles.isDirectory() && !tmpFiles.mkdirs())
				return false;
			try {
				new File(data, "Android/data/.nomedia").createNewFile();
				for (String name : names)
					Os.symlink("../../../../files/" + name, new File(tmpFiles, name).getPath());
				final File media = new File(data, "Android/media/" + getPackageName());
				media.getParentFile().mkdirs();
				if (new File(data, "files/media").isDirectory() && !isLink(media) && !media.exists())
					Os.symlink("../../files/media", media.getPath());
			} catch (ErrnoException | IOException e) {
				Slog.w(TAG, "Unable to link the old external files: " + e);
				return false;
			}
			if (!tmp.renameTo(appDir)) {
				Slog.w(TAG, "Unable to move " + tmp + " to " + appDir);
				return false;
			}
			legacy_external_files = false;
			return true;
		}
	}

	private static boolean isLink(File f) {
		try {
			return OsConstants.S_ISLNK(Os.lstat(f.getPath()).st_mode);
		} catch (ErrnoException e) {
			return false;
		}
	}

	private File makeExternalDir(File dir) {
		if (!dir.exists() && isLink(dir))
			dir.delete();
		if (!dir.exists() && !dir.mkdirs() && !dir.exists()) {
			Slog.w(TAG, "Unable to create external directory " + dir.getPath());
			return null;
		}
		return dir;
	}

	@Override
	public File getExternalFilesDir(String type) {
		if (!linkLegacyExternalFiles())
			return null;
		File dir = makeExternalDir(new File(Environment.getExternalStorageDirectory(), "Android/data/" + getPackageName() + "/files"));
		if (dir == null || type == null)
			return dir;
		return makeExternalDir(new File(dir, type));
	}

	@Override
	public File[] getExternalFilesDirs(String type) {
		return withRemovable(getExternalFilesDir(type), "Android/data/" + getPackageName() + "/files" + (type == null ? "" : "/" + type));
	}

	// As ContextImpl: the folder of the app on each mounted USB drive follows the primary folder. A drive that
	// refuses the folder gives null.
	private static File[] withRemovable(File primary, String relative) {
		ArrayList<File> dirs = new ArrayList<File>();
		dirs.add(primary);
		for (android.os.storage.StorageVolume volume : android.os.storage.StorageManager.volumes()) {
			if (volume.isPrimary() || !android.os.Environment.MEDIA_MOUNTED.equals(volume.getState()))
				continue;
			File dir = new File(volume.getPathFile(), relative);
			dirs.add(dir.isDirectory() || dir.mkdirs() ? dir : null);
		}
		return dirs.toArray(new File[dirs.size()]);
	}

	@Override
	public File getObbDir() {
		if (obb_dir == null) {
			obb_dir = new File(Environment.getExternalStorageDirectory(), "Android/obb/" + getPackageName());
		}
		if (!obb_dir.exists()) {
			if (!obb_dir.mkdirs()) {
				if (obb_dir.exists()) {
					// spurious failure; probably racing with another process for this app
					return obb_dir;
				}
				Slog.w(TAG, "Unable to create obb directory >" + obb_dir.getPath() + "<");
				return null;
			}
		}
		return obb_dir;
	}

	@Override
	public File[] getObbDirs() {
		return new File[] {getObbDir()};
	}

	@Override
	public File getCacheDir() {
		if (cache_dir == null) {
			cache_dir = new File(getDataDirFile(), "cache");
		}
		if (!cache_dir.exists()) {
			if (!cache_dir.mkdirs()) {
				if (cache_dir.exists()) {
					// spurious failure; probably racing with another process for this app
					return cache_dir;
				}
				Slog.w(TAG, "Unable to create cache directory >" + cache_dir.getPath() + "<");
				return null;
			}
		}
		return cache_dir;
	}

	@Override
	public File getExternalCacheDir() {
		if (!linkLegacyExternalFiles())
			return null;
		return makeExternalDir(new File(Environment.getExternalStorageDirectory(), "Android/data/" + getPackageName() + "/cache"));
	}

	@Override
	public File[] getExternalCacheDirs() {
		return withRemovable(getExternalCacheDir(), "Android/data/" + getPackageName() + "/cache");
	}

	@Override
	public File getNoBackupFilesDir() {
		if (nobackup_dir == null) {
			nobackup_dir = new File(getDataDirFile(), "no_backup/" + getPackageName());
		}
		if (!nobackup_dir.exists()) {
			if (!nobackup_dir.mkdirs()) {
				if (nobackup_dir.exists()) {
					// spurious failure; probably racing with another process for this app
					return nobackup_dir;
				}
				Slog.w(TAG, "Unable to create no_backup directory >" + nobackup_dir.getPath() + "<");
				return null;
			}
		}
		return nobackup_dir;
	}

	private File getPreferencesDir() {
		if (prefs_dir == null) {
			prefs_dir = new File(getDataDirFile(), "shared_prefs");
		}
		return prefs_dir;
	}

	@Override
	public File[] getExternalMediaDirs() {
		if (!linkLegacyExternalFiles())
			return new File[] {null};
		return withRemovable(makeExternalDir(new File(Environment.getExternalStorageDirectory(), "Android/media/" + getPackageName())), "Android/media/" + getPackageName());
	}

	@Override
	public File getDir(String name, int mode) {
		File dir = makeFilename(getDataDir(), "app_" + name);
		if (!dir.exists()) {
			if (!dir.mkdirs()) {
				if (dir.exists()) {
					// spurious failure; probably racing with another process for this app
					return dir;
				}
				Slog.w(TAG, "Unable to create directory >" + dir.getPath() + "<");
				return null;
			}
		}
		return dir;
	}

	@Override
	public File getFileStreamPath(String name) {
		return makeFilename(getFilesDir(), name);
	}

	@Override
	public File getSharedPreferencesPath(String name) {
		return makeFilename(getPreferencesDir(), name + ".xml");
	}

	private static Map<File, SharedPreferences> sharedPrefs = new HashMap<File, SharedPreferences>();

	@Override
	public SharedPreferences getSharedPreferences(String name, int mode) {
		if (Log.isLoggable(TAG, Log.VERBOSE))
			Slog.v(TAG, "\n\n...> getSharedPreferences(" + name + ")\n\n");
		return getSharedPreferences(getSharedPreferencesPath(name), mode);
	}

	@Override
	public SharedPreferences getSharedPreferences(File file, int mode) {
		synchronized (ContextImpl.class) {
			SharedPreferences prefs = sharedPrefs.get(file);
			if (prefs == null) {
				prefs = new SharedPreferencesImpl(file, mode);
				sharedPrefs.put(file, prefs);
			}
			return prefs;
		}
	}

	@Override
	public FileInputStream openFileInput(String name) throws FileNotFoundException {
		if (Log.isLoggable(TAG, Log.VERBOSE))
			Slog.v(TAG, "openFileInput called for: '" + name + "'");
		return new FileInputStream(makeFilename(getFilesDir(), name));
	}

	@Override
	public FileOutputStream openFileOutput(String name, int mode) throws java.io.FileNotFoundException {
		if (Log.isLoggable(TAG, Log.VERBOSE))
			Slog.v(TAG, "openFileOutput called for: '" + name + "'");
		final boolean append = (mode & MODE_APPEND) != 0;
		File f = makeFilename(getFilesDir(), name);
		try {
			return new FileOutputStream(f, append);
		} catch (FileNotFoundException e) {
		}
		f.getParentFile().mkdir();
		return new FileOutputStream(f, append);
	}

	@Override
	public boolean deleteFile(String name) {
		File f = makeFilename(getFilesDir(), name);
		return f.delete();
	}

	@Override
	public File getCodeCacheDir() {
		File dir = new File(getDataDirFile(), "code_cache");
		if (!dir.exists() && !dir.mkdirs() && !dir.exists()) {
			Slog.w(TAG, "Unable to create code cache directory " + dir.getPath());
			return null;
		}
		return dir;
	}

	@Override
	public File getDatabasePath(String dbName) {
		File databaseFile;
		File databaseDir;
		if (dbName.startsWith("/")) {
			databaseFile = new File(dbName);
			databaseDir = databaseFile.getParentFile();
		} else {
			databaseDir = new File(getDataDirFile(), "databases");
			databaseFile = new File(databaseDir, dbName);
		}
		if (!databaseDir.exists())
			databaseDir.mkdirs();
		return databaseFile;
	}

	@Override
	public SQLiteDatabase openOrCreateDatabase(String name, int mode, SQLiteDatabase.CursorFactory factory) {
		return openOrCreateDatabase(name, mode, factory, null);
	}

	@Override
	public SQLiteDatabase openOrCreateDatabase(String filename, int mode, SQLiteDatabase.CursorFactory factory, DatabaseErrorHandler errorHandler) {
		int flags = SQLiteDatabase.CREATE_IF_NECESSARY;
		if ((mode & MODE_ENABLE_WRITE_AHEAD_LOGGING) != 0) {
			flags |= SQLiteDatabase.ENABLE_WRITE_AHEAD_LOGGING;
		}
		if ((mode & MODE_NO_LOCALIZED_COLLATORS) != 0) {
			flags |= SQLiteDatabase.NO_LOCALIZED_COLLATORS;
		}
		SQLiteDatabase db = SQLiteDatabase.openDatabase(getDatabasePath(filename).getPath(), factory, flags, errorHandler);
		return db;
	}

	@Override
	public boolean deleteDatabase(String name) {
		try {
			return SQLiteDatabase.deleteDatabase(getDatabasePath(name));
		} catch (Exception e) {
		}
		return false;
	}

	@Override
	public String[] fileList() {
		String[] names = getFilesDir().list();
		return names != null ? names : new String[0];
	}

	@Override
	public String[] databaseList() {
		File databaseDir = new File(getDataDirFile(), "databases");
		if (databaseDir.exists()) {
			return databaseDir.list();
		} else {
			return new String[0];
		}
	}

	private Intent stickyIntentFor(IntentFilter filter) {
		if (filter.hasAction(ConnectivityManager.CONNECTIVITY_ACTION)) {
			android.net.NetworkInfo info = null;
			boolean online = false;
			try {
				ConnectivityManager cm = new ConnectivityManager();
				info = cm.getActiveNetworkInfo();
				online = info != null && info.isConnected();
				if (info == null)
					info = cm.getNetworkInfo(ConnectivityManager.TYPE_WIFI);
			} catch (RuntimeException e) {
			}
			Intent sticky = new Intent(ConnectivityManager.CONNECTIVITY_ACTION);
			sticky.putExtra("networkInfo", info);
			sticky.putExtra("networkType", info != null ? info.getType() : ConnectivityManager.TYPE_WIFI);
			sticky.putExtra("inetCondition", online ? 100 : 0);
			sticky.putExtra("extraInfo", info != null ? info.getExtraInfo() : null);
			if (!online)
				sticky.putExtra("noConnectivity", true);
			return sticky;
		}
		if (filter.hasAction(Intent.ACTION_BATTERY_CHANGED)) {
			// a TV has no battery and runs on mains power
			Intent sticky = new Intent(Intent.ACTION_BATTERY_CHANGED);
			sticky.putExtra("present", false);
			sticky.putExtra("plugged", 1);
			sticky.putExtra("level", 100);
			sticky.putExtra("scale", 100);
			sticky.putExtra("status", 1);
			sticky.putExtra("health", 1);
			return sticky;
		}
		return null;
	}

	@Override
	public AssetManager getAssets() {
		return resources.getAssets();
	}

	@Override
	public PackageManager getPackageManager() {
		return package_manager;
	}

	@Override
	public ContentResolver getContentResolver() {
		return contentResolver;
	}

	@Override
	public Looper getMainLooper() {
		return Looper.getMainLooper();
	}

	@Override
	public Executor getMainExecutor() {
		return new HandlerExecutor(getMainThreadHandler());
	}

	@Override
	public Handler getMainThreadHandler() {
		return new Handler(Looper.getMainLooper());
	}

	@Override
	public Context getApplicationContext() {
		return AtlLoadedApp.getPrimaryApplication().getApplication();
	}

	@Override
	public String getPackageName() {
		return getApplicationInfo().packageName;
	}

	@Override
	public String getBasePackageName() {
		return getPackageName();
	}

	@Override
	public String getOpPackageName() {
		String primary = AtlLoadedApp.getPrimaryPackageName();
		return primary != null ? primary : getPackageName();
	}

	@Override
	public String getAttributionTag() {
		return attributionSource.getAttributionTag();
	}

	@Override
	public ContextParams getParams() {
		return params;
	}

	@Override
	public AttributionSource getAttributionSource() {
		return attributionSource;
	}

	@Override
	public UserHandle getUser() {
		return user;
	}

	@Override
	public int getUserId() {
		return user.getIdentifier();
	}

	@Override
	public String getPackageCodePath() {
		return getApplicationInfo().sourceDir;
	}

	@Override
	public String getPackageResourcePath() {
		return getApplicationInfo().sourceDir;
	}

	@Override
	public File getPreloadsFileCache() {
		return Environment.getDataPreloadsFileCacheDirectory(getPackageName());
	}

	@Override
	public File getCrateDir(String crateId) {
		if (!FileUtils.isValidExtFilename(crateId))
			throw new IllegalArgumentException("crateId is not a valid name: " + crateId);
		File folder = new File(getDataDir(), "crates/" + crateId);
		folder.mkdirs();
		return folder;
	}

	private static int moveFiles(File sourceDir, File targetDir, final String prefix) {
		if (sourceDir.equals(targetDir))
			return 0;
		targetDir.mkdirs();
		int moved = 0;
		for (File source : FileUtils.listFilesOrEmpty(sourceDir, (dir, name) -> name.startsWith(prefix))) {
			File target = new File(targetDir, source.getName());
			try {
				FileUtils.copyFileOrThrow(source, target);
				FileUtils.copyPermissions(source, target);
				if (!source.delete())
					throw new IOException("Failed to clean up " + source);
				if (moved != -1)
					moved++;
			} catch (IOException e) {
				Log.w(TAG, "Failed to migrate " + source + ": " + e);
				moved = -1;
			}
		}
		return moved;
	}

	@Override
	public boolean moveDatabaseFrom(Context sourceContext, String name) {
		synchronized (ContextImpl.class) {
			File source = sourceContext.getDatabasePath(name);
			return moveFiles(source.getParentFile(), getDatabasePath(name).getParentFile(), source.getName()) != -1;
		}
	}

	@Override
	public boolean moveSharedPreferencesFrom(Context sourceContext, String name) {
		synchronized (ContextImpl.class) {
			File source = sourceContext.getSharedPreferencesPath(name);
			File target = getSharedPreferencesPath(name);
			int moved = moveFiles(source.getParentFile(), target.getParentFile(), source.getName());
			if (moved > 0) {
				sharedPrefs.remove(source);
				sharedPrefs.remove(target);
			}
			return moved != -1;
		}
	}

	@Override
	public boolean deleteSharedPreferences(String name) {
		synchronized (ContextImpl.class) {
			File prefs = getSharedPreferencesPath(name);
			File backup = SharedPreferencesImpl.makeBackupFile(prefs);
			sharedPrefs.remove(prefs);
			prefs.delete();
			backup.delete();
			return !(prefs.exists() || backup.exists());
		}
	}

	// The app runs in one process, so no other process changes the files.
	@Override
	public void reloadSharedPreferences() {}

	private WallpaperManager getWallpaperManager() {
		return getSystemService(WallpaperManager.class);
	}

	@Override
	public Drawable getWallpaper() {
		return getWallpaperManager().getDrawable();
	}

	@Override
	public Drawable peekWallpaper() {
		return getWallpaperManager().peekDrawable();
	}

	@Override
	public int getWallpaperDesiredMinimumWidth() {
		return getWallpaperManager().getDesiredMinimumWidth();
	}

	@Override
	public int getWallpaperDesiredMinimumHeight() {
		return getWallpaperManager().getDesiredMinimumHeight();
	}

	@Override
	public void setWallpaper(Bitmap bitmap) throws IOException {
		getWallpaperManager().setBitmap(bitmap);
	}

	@Override
	public void setWallpaper(InputStream data) throws IOException {
		getWallpaperManager().setStream(data);
	}

	@Override
	public void clearWallpaper() throws IOException {
		getWallpaperManager().clear();
	}

	@Override
	public void startActivityAsUser(Intent intent, UserHandle user) {
		startActivity(intent);
	}

	@Override
	public void startActivityAsUser(Intent intent, Bundle options, UserHandle user) {
		startActivity(intent, options);
	}

	@Override
	public void startActivities(Intent[] intents) {
		startActivities(intents, null);
	}

	@Override
	public void startActivities(Intent[] intents, Bundle options) {
		if ((intents[0].getFlags() & Intent.FLAG_ACTIVITY_NEW_TASK) == 0)
			throw new AndroidRuntimeException("Calling startActivities() from outside of an Activity "
			    + " context requires the FLAG_ACTIVITY_NEW_TASK flag on first Intent."
			    + " Is this really what you want?");
		Instrumentation instrumentation = ActivityThread.currentActivityThread().getInstrumentation();
		ActivityClient.beginSequence();
		try {
			for (int i = 0; i < intents.length; i++)
				instrumentation.execStartActivity(this, null, null, (Activity)null, intents[i], -1, i == intents.length - 1 ? options : null);
		} finally {
			ActivityClient.endSequence();
		}
	}

	@Override
	public int startActivitiesAsUser(Intent[] intents, Bundle options, UserHandle user) {
		startActivities(intents, options);
		return ActivityManager.START_SUCCESS;
	}

	@Override
	public void startIntentSender(IntentSender intent, Intent fillInIntent, int flagsMask, int flagsValues, int extraFlags) throws IntentSender.SendIntentException {
		startIntentSender(intent, fillInIntent, flagsMask, flagsValues, extraFlags, null);
	}

	@Override
	public void startIntentSender(IntentSender intent, Intent fillInIntent, int flagsMask, int flagsValues, int extraFlags, Bundle options) throws IntentSender.SendIntentException {
		if (!(intent.getTarget() instanceof PendingIntent.Target))
			throw new IntentSender.SendIntentException();
		try {
			((PendingIntent.Target)intent.getTarget()).pendingIntent.sendFrom(fillInIntent, flagsMask, flagsValues, options);
		} catch (PendingIntent.CanceledException e) {
			throw new IntentSender.SendIntentException(e);
		}
	}

	// The receivers belong to the app itself, so the permissions and operations of a broadcast are not checked.
	@Override
	public void sendBroadcast(Intent intent) {
		AtlBroadcasts.send(intent);
	}

	@Override
	public void sendBroadcast(Intent intent, String receiverPermission) {
		sendBroadcast(intent);
	}

	@Override
	public void sendBroadcast(Intent intent, String receiverPermission, Bundle options) {
		sendBroadcast(intent);
	}

	@Override
	public void sendBroadcast(Intent intent, String receiverPermission, int appOp) {
		sendBroadcast(intent);
	}

	@Override
	public void sendBroadcastMultiplePermissions(Intent intent, String[] receiverPermissions) {
		sendBroadcast(intent);
	}

	@Override
	public void sendBroadcastMultiplePermissions(Intent intent, String[] receiverPermissions, Bundle options) {
		sendBroadcast(intent);
	}

	@Override
	public void sendBroadcastMultiplePermissions(Intent intent, String[] receiverPermissions, String[] excludedPermissions) {
		sendBroadcast(intent);
	}

	@Override
	public void sendBroadcastAsUserMultiplePermissions(Intent intent, UserHandle user, String[] receiverPermissions) {
		sendBroadcast(intent);
	}

	@Override
	public void sendBroadcastAsUser(Intent intent, UserHandle user) {
		sendBroadcast(intent);
	}

	@Override
	public void sendBroadcastAsUser(Intent intent, UserHandle user, String receiverPermission) {
		sendBroadcast(intent);
	}

	@Override
	public void sendBroadcastAsUser(Intent intent, UserHandle user, String receiverPermission, Bundle options) {
		sendBroadcast(intent);
	}

	@Override
	public void sendBroadcastAsUser(Intent intent, UserHandle user, String receiverPermission, int appOp) {
		sendBroadcast(intent);
	}

	@Override
	public void sendOrderedBroadcast(Intent intent, String receiverPermission) {
		sendOrderedBroadcast(intent, receiverPermission, null, null, Activity.RESULT_OK, null, null);
	}

	@Override
	public void sendOrderedBroadcast(Intent intent, String receiverPermission, BroadcastReceiver resultReceiver, Handler scheduler,
	                                 int initialCode, String initialData, Bundle initialExtras) {
		AtlBroadcasts.sendOrdered(outer_context, intent, resultReceiver, scheduler, initialCode, initialData, initialExtras);
	}

	@Override
	public void sendOrderedBroadcast(Intent intent, String receiverPermission, Bundle options, BroadcastReceiver resultReceiver,
	                                 Handler scheduler, int initialCode, String initialData, Bundle initialExtras) {
		sendOrderedBroadcast(intent, receiverPermission, resultReceiver, scheduler, initialCode, initialData, initialExtras);
	}

	@Override
	public void sendOrderedBroadcast(Intent intent, String receiverPermission, int appOp, BroadcastReceiver resultReceiver,
	                                 Handler scheduler, int initialCode, String initialData, Bundle initialExtras) {
		sendOrderedBroadcast(intent, receiverPermission, resultReceiver, scheduler, initialCode, initialData, initialExtras);
	}

	@Override
	public void sendOrderedBroadcast(Intent intent, String receiverPermission, String receiverAppOp, BroadcastReceiver resultReceiver,
	                                 Handler scheduler, int initialCode, String initialData, Bundle initialExtras) {
		sendOrderedBroadcast(intent, receiverPermission, resultReceiver, scheduler, initialCode, initialData, initialExtras);
	}

	@Override
	public void sendOrderedBroadcast(Intent intent, int initialCode, String receiverPermission, String receiverAppOp, BroadcastReceiver resultReceiver,
	                                 Handler scheduler, String initialData, Bundle initialExtras, Bundle options) {
		sendOrderedBroadcast(intent, receiverPermission, resultReceiver, scheduler, initialCode, initialData, initialExtras);
	}

	@Override
	public void sendOrderedBroadcastAsUser(Intent intent, UserHandle user, String receiverPermission, BroadcastReceiver resultReceiver,
	                                       Handler scheduler, int initialCode, String initialData, Bundle initialExtras) {
		sendOrderedBroadcast(intent, receiverPermission, resultReceiver, scheduler, initialCode, initialData, initialExtras);
	}

	@Override
	public void sendOrderedBroadcastAsUser(Intent intent, UserHandle user, String receiverPermission, int appOp, BroadcastReceiver resultReceiver,
	                                       Handler scheduler, int initialCode, String initialData, Bundle initialExtras) {
		sendOrderedBroadcast(intent, receiverPermission, resultReceiver, scheduler, initialCode, initialData, initialExtras);
	}

	@Override
	public void sendOrderedBroadcastAsUser(Intent intent, UserHandle user, String receiverPermission, int appOp, Bundle options,
	                                       BroadcastReceiver resultReceiver, Handler scheduler, int initialCode, String initialData, Bundle initialExtras) {
		sendOrderedBroadcast(intent, receiverPermission, resultReceiver, scheduler, initialCode, initialData, initialExtras);
	}

	@Override
	public void sendStickyBroadcast(Intent intent) {
		AtlBroadcasts.addSticky(intent);
		sendBroadcast(intent);
	}

	@Override
	public void sendStickyBroadcast(Intent intent, Bundle options) {
		sendStickyBroadcast(intent);
	}

	@Override
	public void sendStickyOrderedBroadcast(Intent intent, BroadcastReceiver resultReceiver, Handler scheduler, int initialCode, String initialData, Bundle initialExtras) {
		AtlBroadcasts.addSticky(intent);
		sendOrderedBroadcast(intent, null, resultReceiver, scheduler, initialCode, initialData, initialExtras);
	}

	@Override
	public void removeStickyBroadcast(Intent intent) {
		AtlBroadcasts.removeSticky(intent);
	}

	@Override
	public void sendStickyBroadcastAsUser(Intent intent, UserHandle user) {
		sendStickyBroadcast(intent);
	}

	@Override
	public void sendStickyBroadcastAsUser(Intent intent, UserHandle user, Bundle options) {
		sendStickyBroadcast(intent);
	}

	@Override
	public void sendStickyOrderedBroadcastAsUser(Intent intent, UserHandle user, BroadcastReceiver resultReceiver, Handler scheduler,
	                                             int initialCode, String initialData, Bundle initialExtras) {
		sendStickyOrderedBroadcast(intent, resultReceiver, scheduler, initialCode, initialData, initialExtras);
	}

	@Override
	public void removeStickyBroadcastAsUser(Intent intent, UserHandle user) {
		removeStickyBroadcast(intent);
	}

	@Override
	public Intent registerReceiver(BroadcastReceiver receiver, IntentFilter filter) {
		return registerReceiver(receiver, filter, null, null);
	}

	@Override
	public Intent registerReceiver(BroadcastReceiver receiver, IntentFilter filter, int flags) {
		return registerReceiver(receiver, filter, null, null);
	}

	@Override
	public Intent registerReceiver(BroadcastReceiver receiver, IntentFilter filter, String broadcastPermission, Handler scheduler) {
		return AtlBroadcasts.register(outer_context, receiver, filter, scheduler, stickyIntentFor(filter));
	}

	@Override
	public Intent registerReceiver(BroadcastReceiver receiver, IntentFilter filter, String broadcastPermission, Handler scheduler, int flags) {
		return registerReceiver(receiver, filter, broadcastPermission, scheduler);
	}

	@Override
	public Intent registerReceiverForAllUsers(BroadcastReceiver receiver, IntentFilter filter, String broadcastPermission, Handler scheduler) {
		return registerReceiver(receiver, filter, broadcastPermission, scheduler);
	}

	@Override
	public Intent registerReceiverAsUser(BroadcastReceiver receiver, UserHandle user, IntentFilter filter, String broadcastPermission, Handler scheduler) {
		return registerReceiver(receiver, filter, broadcastPermission, scheduler);
	}

	@Override
	public void unregisterReceiver(BroadcastReceiver receiver) {
		AtlBroadcasts.unregister(receiver);
	}

	@Override
	public ComponentName startForegroundService(Intent service) {
		return startService(service);
	}

	@Override
	public ComponentName startForegroundServiceAsUser(Intent service, UserHandle user) {
		return startForegroundService(service);
	}

	@Override
	public ComponentName startServiceAsUser(Intent service, UserHandle user) {
		return startService(service);
	}

	@Override
	public boolean stopServiceAsUser(Intent service, UserHandle user) {
		return stopService(service);
	}

	// An isolated service runs in the process of the app too.
	@Override
	public boolean bindIsolatedService(Intent service, int flags, String instanceName, Executor executor, ServiceConnection conn) {
		return bindService(service, flags, executor, conn);
	}

	@Override
	public boolean bindServiceAsUser(Intent service, ServiceConnection conn, int flags, UserHandle user) {
		return bindService(service, conn, flags);
	}

	@Override
	public boolean bindServiceAsUser(Intent service, ServiceConnection conn, int flags, Handler handler, UserHandle user) {
		return bindService(service, flags, handler::post, conn);
	}

	@Override
	public void updateServiceGroup(ServiceConnection conn, int group, int importance) {}

	// A package manager of Android starts an instrumentation. This layer starts it from its own command line.
	@Override
	public boolean startInstrumentation(ComponentName className, String profileFile, Bundle arguments) {
		Slog.w(TAG, "cannot start the instrumentation " + className);
		return false;
	}

	@Override
	public int checkPermission(String permission, int pid, int uid) {
		if (permission == null)
			throw new IllegalArgumentException("permission is null");
		if (uid == Process.myUid() || uid == getApplicationInfo().uid) {
			if (pid == Process.myPid() && params.isRenouncedPermission(permission))
				return PackageManager.PERMISSION_DENIED;
			return getPackageManager().checkPermission(permission, getPackageName());
		}
		return uid == Process.ROOT_UID || uid == Process.SYSTEM_UID ? PackageManager.PERMISSION_GRANTED : PackageManager.PERMISSION_DENIED;
	}

	@Override
	public int checkPermission(String permission, int pid, int uid, IBinder callerToken) {
		return checkPermission(permission, pid, uid);
	}

	@Override
	public int checkCallingPermission(String permission) {
		if (permission == null)
			throw new IllegalArgumentException("permission is null");
		int pid = Binder.getCallingPid();
		return pid != Process.myPid() ? checkPermission(permission, pid, Binder.getCallingUid()) : PackageManager.PERMISSION_DENIED;
	}

	@Override
	public int checkCallingOrSelfPermission(String permission) {
		return checkPermission(permission, Binder.getCallingPid(), Binder.getCallingUid());
	}

	@Override
	public int checkSelfPermission(String permission) {
		return checkPermission(permission, Process.myPid(), Process.myUid());
	}

	private static void enforce(String permission, int result, boolean selfToo, int uid, String message) {
		if (result != PackageManager.PERMISSION_GRANTED)
			throw new SecurityException((message != null ? message + ": " : "")
			    + (selfToo ? "Neither user " + uid + " nor current process has " : "uid " + uid + " does not have ") + permission + ".");
	}

	@Override
	public void enforcePermission(String permission, int pid, int uid, String message) {
		enforce(permission, checkPermission(permission, pid, uid), false, uid, message);
	}

	@Override
	public void enforceCallingPermission(String permission, String message) {
		enforce(permission, checkCallingPermission(permission), false, Binder.getCallingUid(), message);
	}

	@Override
	public void enforceCallingOrSelfPermission(String permission, String message) {
		enforce(permission, checkCallingOrSelfPermission(permission), true, Binder.getCallingUid(), message);
	}

	// All providers run in the process of the app, so a grant changes nothing.
	@Override
	public void grantUriPermission(String toPackage, Uri uri, int modeFlags) {}

	@Override
	public void revokeUriPermission(Uri uri, int modeFlags) {}

	@Override
	public void revokeUriPermission(String targetPackage, Uri uri, int modeFlags) {}

	@Override
	public int checkUriPermission(Uri uri, int pid, int uid, int modeFlags) {
		if (uid == Process.ROOT_UID && uid != Process.myUid())
			return PackageManager.PERMISSION_GRANTED;
		if (uid != Process.myUid() && uid != getApplicationInfo().uid)
			return PackageManager.PERMISSION_DENIED;
		if (!ContentResolver.SCHEME_CONTENT.equals(uri.getScheme()))
			return PackageManager.PERMISSION_DENIED;
		// The app has access to each provider that exists.
		return AtlContentProviders.get(ContentProvider.getAuthorityWithoutUserId(uri.getAuthority())) != null ? PackageManager.PERMISSION_GRANTED : PackageManager.PERMISSION_DENIED;
	}

	@Override
	public int checkUriPermission(Uri uri, int pid, int uid, int modeFlags, IBinder callerToken) {
		return checkUriPermission(uri, pid, uid, modeFlags);
	}

	@Override
	public int checkUriPermission(Uri uri, String readPermission, String writePermission, int pid, int uid, int modeFlags) {
		if ((modeFlags & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0
		    && (readPermission == null || checkPermission(readPermission, pid, uid) == PackageManager.PERMISSION_GRANTED))
			return PackageManager.PERMISSION_GRANTED;
		if ((modeFlags & Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != 0
		    && (writePermission == null || checkPermission(writePermission, pid, uid) == PackageManager.PERMISSION_GRANTED))
			return PackageManager.PERMISSION_GRANTED;
		return uri != null ? checkUriPermission(uri, pid, uid, modeFlags) : PackageManager.PERMISSION_DENIED;
	}

	@Override
	public int checkCallingUriPermission(Uri uri, int modeFlags) {
		int pid = Binder.getCallingPid();
		return pid != Process.myPid() ? checkUriPermission(uri, pid, Binder.getCallingUid(), modeFlags) : PackageManager.PERMISSION_DENIED;
	}

	@Override
	public int checkCallingOrSelfUriPermission(Uri uri, int modeFlags) {
		return checkUriPermission(uri, Binder.getCallingPid(), Binder.getCallingUid(), modeFlags);
	}

	@Override
	public int[] checkUriPermissions(List<Uri> uris, int pid, int uid, int modeFlags) {
		int[] results = new int[uris.size()];
		for (int i = 0; i < results.length; i++)
			results[i] = checkUriPermission(uris.get(i), pid, uid, modeFlags);
		return results;
	}

	@Override
	public int[] checkCallingUriPermissions(List<Uri> uris, int modeFlags) {
		int[] results = new int[uris.size()];
		for (int i = 0; i < results.length; i++)
			results[i] = checkCallingUriPermission(uris.get(i), modeFlags);
		return results;
	}

	@Override
	public int[] checkCallingOrSelfUriPermissions(List<Uri> uris, int modeFlags) {
		return checkUriPermissions(uris, Binder.getCallingPid(), Binder.getCallingUid(), modeFlags);
	}

	private static void enforceUri(int modeFlags, int result, boolean selfToo, int uid, Uri uri, String message) {
		if (result == PackageManager.PERMISSION_GRANTED)
			return;
		StringBuilder access = new StringBuilder();
		if ((modeFlags & Intent.FLAG_GRANT_READ_URI_PERMISSION) != 0)
			access.append("read and ");
		if ((modeFlags & Intent.FLAG_GRANT_WRITE_URI_PERMISSION) != 0)
			access.append("write and ");
		if ((modeFlags & Intent.FLAG_GRANT_PERSISTABLE_URI_PERMISSION) != 0)
			access.append("persistable and ");
		if ((modeFlags & Intent.FLAG_GRANT_PREFIX_URI_PERMISSION) != 0)
			access.append("prefix and ");
		if (access.length() <= 5)
			throw new IllegalArgumentException("Unknown permission mode flags: " + modeFlags);
		access.setLength(access.length() - 5);
		throw new SecurityException((message != null ? message + ": " : "")
		    + (selfToo ? "Neither user " + uid + " nor current process has " : "User " + uid + " does not have ") + access + " permission on " + uri + ".");
	}

	@Override
	public void enforceUriPermission(Uri uri, int pid, int uid, int modeFlags, String message) {
		enforceUri(modeFlags, checkUriPermission(uri, pid, uid, modeFlags), false, uid, uri, message);
	}

	@Override
	public void enforceUriPermission(Uri uri, String readPermission, String writePermission, int pid, int uid, int modeFlags, String message) {
		enforceUri(modeFlags, checkUriPermission(uri, readPermission, writePermission, pid, uid, modeFlags), false, uid, uri, message);
	}

	@Override
	public void enforceCallingUriPermission(Uri uri, int modeFlags, String message) {
		enforceUri(modeFlags, checkCallingUriPermission(uri, modeFlags), false, Binder.getCallingUid(), uri, message);
	}

	@Override
	public void enforceCallingOrSelfUriPermission(Uri uri, int modeFlags, String message) {
		enforceUri(modeFlags, checkCallingOrSelfUriPermission(uri, modeFlags), true, Binder.getCallingUid(), uri, message);
	}
}
