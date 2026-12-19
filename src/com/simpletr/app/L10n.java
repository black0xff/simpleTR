package com.simpletr.app;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/**
 * دعم تعدد اللغات: يختار العربية إن كانت لغة الجهاز عربية، وإلا الإنجليزية.
 * استخدام بسيط لا يحتاج Context: L10n.t("key") في أي مكان بالكود.
 * لإضافة سلسلة جديدة: put(key, "النص بالعربية", "English text") أسفل static{}.
 */
final class L10n {
    private L10n() {}

    /** true إن كانت لغة الجهاز الحالية عربية. يُحدَّث تلقائياً عند بدء كل Activity. */
    static volatile boolean AR = detect();

    private static boolean detect() {
        String lang = Locale.getDefault().getLanguage();
        return lang != null && lang.toLowerCase(Locale.ROOT).startsWith("ar");
    }

    /** يُستدعى من onCreate لكل Activity لضمان مطابقة اللغة الحالية (قد تتغيّر من إعدادات النظام). */
    static void refresh() {
        AR = detect();
    }

    private static final Map<String, String[]> T = new HashMap<>();

    private static void put(String key, String ar, String en) {
        T.put(key, new String[]{ar, en});
    }

    static String t(String key) {
        String[] pair = T.get(key);
        if (pair == null) return key;
        return AR ? pair[0] : pair[1];
    }

    static {
        // ───────── مشترك ─────────
        put("ready", "جاهزة", "Ready");
        put("not_setup", "غير مجهزة", "Not set up");
        put("stopped_msg", "تم الإيقاف", "Stopped");
        put("setup_failed_msg", "تعذّر التجهيز", "Setup failed");
        put("update_failed_msg", "تعذّر التحديث", "Update failed");
        put("start_setup", "ابدأ التجهيز", "Start Setup");
        put("start_update", "ابدأ التحديث", "Start Update");
        put("cancel", "إلغاء", "Cancel");
        put("continue_btn", "متابعة", "Continue");
        put("later", "لاحقاً", "Later");
        put("delete", "حذف", "Delete");
        put("save", "حفظ", "Save");
        put("download", "تنزيل", "Download");
        put("run", "تشغيل", "Run");
        put("back", "رجوع", "Back");
        put("send", "إرسال", "Send");
        put("stop", "إيقاف", "Stop");
        put("copy", "نسخ", "Copy");
        put("allow", "سماح", "Allow");
        put("retry", "إعادة المحاولة", "Retry");
        put("restart", "إعادة التشغيل", "Restart");
        put("q_mark", "؟", "?");
        put("suffix_unsupported", "غير مدعوم", "Unsupported");
        put("dot_suffix_unsupported", " · غير مدعوم", " · Unsupported");

        // ───────── MainActivity ─────────
        put("btn_clean", "تنظيف", "Clean");
        put("btn_update_env", "تحديث", "Update");
        put("badge_setup_short", "تجهيز", "Setting up");
        put("env_status_label", "حالة البيئة", "Environment status");
        put("perm_banner_text", "نحتاج إذن الوصول إلى الملفات لفتح ملفات جهازك",
                "File access permission is needed to open device files");
        put("perm_dialog_title", "إذن الوصول إلى الملفات", "File Access Permission");
        put("perm_dialog_msg", "يحتاج التطبيق إلى إذن الوصول إلى الملفات حتى يتمكن من فتح ملفات الذاكرة الداخلية.",
                "The app needs file access permission to reach internal storage files.");
        put("status_setting_up", "جارٍ التجهيز", "Setting up…");
        put("status_updating", "جارٍ التحديث", "Updating…");
        put("status_env_ready", "البيئة جاهزة", "Environment ready");
        put("badge_failed_short", "تعذّر", "Failed");
        put("status_failed_short", "لم يكتمل", "Could not complete");
        put("status_need_setup", "يلزم تجهيز البيئة", "Setup is required");
        put("toast_need_setup_first", "أكمل تجهيز البيئة أولاً", "You must finish setting up the environment first");
        put("toast_open_settings_perm", "افتح إعدادات التطبيق ثم الأذونات ثم الملفات",
                "Open App Settings → Permissions → Files");
        put("clean_dialog_title", "التنظيف وإعادة الضبط", "Clean & Reset");
        put("clean_opt_env", "حذف ملفات البيئة فقط (تبقى السكربتات والكاش)",
                "Delete environment files only (keep scripts and cache)");
        put("clean_opt_all", "حذف كل شيء: البيئة والسكربتات (يبقى الكاش)",
                "Clean everything (environment and scripts, cache stays)");
        put("clean_opt_cache", "مسح كاش التنزيل فقط", "Clear download cache only");
        put("add_file_dialog_title", "إضافة سكربت", "Add Script");
        put("add_opt_import", "استيراد من الجهاز", "Import from device");
        put("add_opt_write", "كتابة سكربت جديد", "Write a new script");
        put("add_opt_download", "تنزيل من رابط", "Download from a link");
        put("toast_unsupported_type", "نوع الملف غير مدعوم", "Unsupported file type");
        put("delete_dialog_title", "حذف السكربت", "Delete Script");
        put("delete_confirm_prefix", "هل تريد حذف ", "Delete ");
        put("toast_file_empty", "الملف فارغ", "File is empty");
        put("toast_enter_url", "أدخل الرابط أولاً", "Please enter a link");
        put("toast_url_scheme", "الرابط يجب أن يبدأ بـ http:// أو https://", "The link must start with http:// or https://");
        put("toast_cleaning", "جارٍ التنظيف…", "Cleaning…");
        put("toast_cache_cleared", "تم مسح كاش التحميل", "Download cache cleared");
        put("hint_filename", "اسم الملف", "File name");
        put("hint_content", "اكتب الكود هنا…", "Type your code here…");
        put("new_file_dialog_title", "سكربت جديد", "New Script");
        put("hint_script_url", "رابط السكربت (https://…)", "Script link (https://...)");
        put("hint_filename_optional", "اسم الملف (اختياري)", "File name (optional)");
        put("hint_note_filename_from_url", "إن تركت اسم الملف فارغاً فسيُؤخذ من نهاية الرابط.",
                "If left empty, the file name will be taken from the end of the link.");
        put("download_dialog_title", "تنزيل من رابط", "Download from a link");
        put("toast_downloading", "جارٍ التنزيل…", "Downloading…");
        put("err_download_failed_prefix", "فشل التنزيل (الرمز ", "Download failed (code ");
        put("err_file_too_large", "حجم الملف يتجاوز الحد المسموح", "File size exceeds the allowed limit");
        put("err_cannot_connect", "تعذّر الاتصال بالرابط", "Could not connect to the link");
        put("toast_read_failed", "تعذّرت قراءة الملف", "Could not read the file");
        put("toast_saved", "تم الحفظ", "Saved");
        put("toast_save_failed", "تعذّر حفظ الملف", "Could not save the file");
        put("empty_no_files", "لا توجد سكربتات بعد", "No scripts yet");
        put("empty_need_setup", "جهّز البيئة أولاً", "The environment must be set up first");
        put("empty_hint_ready", "اضغط على + لإضافة سكربت جديد أو استيراده من جهازك.",
                "Tap + to add a new script or import one from your device.");
        put("empty_hint_not_ready", "اضغط «تجهيز» في الأعلى لإكمال تنزيل البيئة قبل إضافة أي سكربت أو تشغيله.",
                "Tap “Setup” above to finish downloading before adding or running any file.");

        // ───────── Ui ─────────
        put("unit_byte", " بايت", " bytes");
        put("unit_kb_fmt", "%.1f ك.ب", "%.1f KB");
        put("unit_mb_fmt", "%.1f م.ب", "%.1f MB");

        // ───────── RunActivity ─────────
        put("hint_unsupported_file", "نوع الملف غير مدعوم.", "Unsupported file type.");
        put("header_update_env", "تحديث البيئة", "Updating Environment");
        put("header_setup_env", "تجهيز البيئة", "Setting Up Environment");
        put("hint_type_enter", "اكتب هنا ثم اضغط Enter", "Type here, then press Enter");
        put("out_env_ready_dot", "البيئة جاهزة.", "Environment is ready.");
        put("btn_update_again", "تحديث مجدداً", "Update Again");
        put("btn_rescan", "إعادة الفحص", "Rescan");
        put("hint_download_install_failed", "تعذّر إكمال التنزيل أو التثبيت. تحقق من الاتصال بالشبكة وأعد المحاولة.",
                "Could not finish downloading or installing. Check your network and try again.");
        put("status_running", "يعمل", "Running");
        put("warn_interactive_not_supported", "الوضع التفاعلي الكامل غير مدعوم على هذا الجهاز، سيعمل السكربت بالوضع المباشر",
                "Full interactive mode isn't supported here; running in direct mode instead");
        put("info_restart_script_prefix", "إعادة تشغيل السكربت بعد التثبيت (", "Restarting script after install (");
        put("ok_missing_tools_installed", "تم تثبيت الأدوات الناقصة، وستكون جاهزة في التشغيل القادم",
                "Missing tools were installed and will be ready on the next run");
        put("warn_run_failed", "تعذّر إكمال التشغيل.", "Could not finish running.");
        put("status_stopped", "أُوقف", "Stopped");
        put("status_completed", "اكتمل", "Completed");
        put("status_failed_code_prefix", "فشل (", "Failed (");
        put("out_no_output", "انتهى التنفيذ دون أي مخرجات.", "Finished with no output.");
        put("err_permission_denied_path", "رُفض الوصول إلى المسار. تأكد من منح إذن الملفات في الشاشة الرئيسية.",
                "Access to the path was denied. Check file permission on the main screen.");
        put("err_code_error", "في الكود خطأ، راجع رقم السطر في المخرجات أعلاه.",
                "There is an error in the code (check the line number in the output above).");
        put("err_syntax_error", "في الكود خطأ في الصياغة.", "There is a syntax error in the code.");
        put("err_execution_stopped", "توقف التنفيذ قبل أن يكتمل.", "Execution stopped before completion.");
        put("toast_copied", "تم النسخ", "Copied");

        // ───────── CompatShim ─────────
        put("phase_prepare_compat", "تجهيز ملحق التوافق", "Preparing compatibility shim");
        put("ok_compat_prepared", "تم تجهيز ملحق التوافق (إصلاح Bad system call)",
                "Compatibility shim prepared (fixes Bad system call)");
        put("warn_compat_failed", "تعذّر تجهيز ملحق التوافق؛ قد يظهر Bad system call في سكربتات bash",
                "Could not prepare the compatibility shim; Bad system call may appear in bash scripts");

        // ───────── DepResolver ─────────
        put("phase_install_prefix", "تثبيت ", "Installing ");
        put("info_missing_tools_prefix", "الأدوات الناقصة: ", "Missing tools: ");
        put("phase_install_pkgs", "تثبيت حزم", "Installing packages");
        put("info_pkgs_required_prefix", "حزم مطلوبة (@apk): ", "Required packages (@apk): ");
        put("ok_pkgs_installed", "تم تثبيت الحزم", "Packages installed");
        put("warn_pkg_install_failed_prefix", "تعذّر تثبيت الحزمة: ", "Could not install package: ");
        put("phase_install_pip", "تثبيت pip", "Installing pip packages");
        put("info_pip_required_prefix", "مكتبات بايثون مطلوبة (@pip): ", "Required Python libraries (@pip): ");
        put("ok_pip_installed", "تم تثبيت مكتبات pip", "pip libraries installed");
        put("warn_pip_failed", "تعذّر تثبيت بعض مكتبات pip", "Could not install some pip libraries");
        put("phase_install_npm", "تثبيت npm", "Installing npm packages");
        put("info_npm_required_prefix", "حزم npm مطلوبة (@npm): ", "Required npm packages (@npm): ");
        put("ok_npm_installed", "تم تثبيت حزم npm", "npm packages installed");
        put("warn_npm_failed", "تعذّر تثبيت بعض حزم npm", "Could not install some npm packages");
        put("phase_setup", "إعداد", "Setup");
        put("info_setup_exec_prefix", "تنفيذ (@setup): ", "Running (@setup): ");
        put("ok_setup_done", "تم تنفيذ الإعداد", "Setup executed");
        put("warn_setup_cmd_failed_prefix", "فشل أمر @setup: ", "@setup command failed: ");
        put("ok_installed_prefix", "تم تثبيت ", "Installed ");
        put("warn_pkg_not_found_prefix", "تعذّر إيجاد حزمة للأداة: ", "Could not find a package for the tool: ");
        put("info_py_lib_missing_prefix", "مكتبة بايثون ناقصة: ", "Missing Python library: ");
        put("ok_installed_via_pip_suffix", " عبر pip", " via pip");
        put("warn_py_lib_failed_prefix", "تعذّر تثبيت مكتبة بايثون: ", "Could not install Python library: ");

        // ───────── EnvManager ─────────
        put("log_runtime_from_cache", "• أداة التشغيل من الكاش (دون تحميل)", "• Runtime tool from cache (no download)");
        put("step_download_runtime", "تحميل أداة التشغيل", "Downloading runtime tool");
        put("label_runtime_tool", "أداة التشغيل", "Runtime tool");
        put("err_verify_runtime_failed", "تعذر التحقق من أداة التشغيل", "Could not verify the runtime tool");
        put("step_prepare_runtime", "تجهيز أداة التشغيل", "Preparing runtime tool");
        put("log_sysfiles_from_cache", "• ملفات النظام من الكاش (دون تحميل)", "• System files from cache (no download)");
        put("step_download_sysfiles", "تحميل ملفات النظام", "Downloading system files");
        put("log_trying_source_prefix", "• تجربة مصدر النظام: ", "• Trying system source: ");
        put("label_sysfiles", "ملفات النظام", "System files");
        put("log_sysfiles_downloaded_prefix", "• تم تحميل ملفات النظام من ", "• System files downloaded from ");
        put("log_download_failed_prefix", "• تعذر التحميل من ", "• Download failed from ");
        put("err_sysfiles_all_failed", "تعذر تحميل ملفات النظام من جميع المصادر", "Could not download system files from any source");
        put("step_extract_system", "فك ضغط النظام", "Extracting system");
        put("log_extracted_cached", "• تم فك ضغط ملفات النظام (النسخة محفوظة في الكاش)",
                "• System files extracted (copy saved in cache)");
        put("step_prepare_sysfiles", "تجهيز ملفات النظام", "Preparing system files");
        put("step_fetch_pkglist", "جلب قائمة الحزم", "Fetching package list");
        put("err_fetch_pkglist_failed", "تعذر جلب قائمة الحزم من المصادر المتاحة",
                "Could not fetch the package list from any available source");
        put("step_download_install_pkgs", "تحميل وتثبيت الحزم", "Downloading and installing packages");
        put("err_download_install_pkgs_failed", "تعذر إتمام تحميل أو تثبيت الحزم",
                "Could not finish downloading or installing packages");
        put("log_setup_complete", "اكتمل التجهيز بنجاح (100%).", "Setup completed successfully (100%).");
        put("step_update_pkgs", "تحديث الحزم", "Updating packages");
        put("err_update_pkgs_failed", "تعذر إتمام تحديث الحزم", "Could not finish updating packages");
        put("log_update_complete", "اكتمل التحديث بنجاح (100%).", "Update completed successfully (100%).");
        put("log_pkglist_from_cache", "• قائمة الحزم من الكاش (دون تحميل)", "• Package list from cache (no download)");
        put("step_fetch_pkglist_paren_prefix", "جلب قائمة الحزم (", "Fetching package list (");
        put("log_fetch_pkglist_isolated_prefix", "• جلب قائمة الحزم عبر الشبكة المعزولة من ",
                "• Fetching package list over the isolated network from ");
        put("label_index_main", "فهرس main", "main index");
        put("label_index_community", "فهرس community", "community index");
        put("log_index_fetched_prefix", "• تم جلب الفهرس بنجاح من ", "• Index fetched successfully from ");
        put("log_fetch_failed_prefix", "• تعذر الجلب من ", "• Fetch failed from ");
        put("log_index_update_failed_use_cache", "• تعذر تحديث الفهرس، سيُستخدم الفهرس المحفوظ سابقاً",
                "• Could not update the index; using the previously cached index");
        put("log_all_pkgs_already_installed", "• جميع الحزم والاعتماديات مثبتة مسبقاً.",
                "• All packages and dependencies are already installed.");
        put("log_pkgs_to_download_prefix", "• عدد الحزم والاعتماديات المطلوب تحميلها: ",
                "• Number of packages and dependencies to download: ");
        put("step_downloading_prefix", "تحميل (", "Downloading (");
        put("log_corrupt_cache_redownload_prefix", "• ملف تالف في الكاش، سيُعاد تحميله: ",
                "• Corrupt file in cache, will re-download: ");
        put("log_pkg_download_failed_prefix", "• تعذر تحميل الحزمة: ", "• Could not download package: ");
        put("log_update_index_retry", "• تحديث الفهرس وإعادة المحاولة...", "• Updating index and retrying…");
        put("log_pkg_ready_prefix", "• جاهز (", "• Ready (");
        put("log_pkg_ready_suffix", ") حزمة (من الكاش أو محمّلة)", ") package (from cache or downloaded)");
        put("step_installing_locally", "تثبيت الحزم محلياً داخل البيئة...", "Installing packages locally inside the environment…");
        put("log_local_install_start", "• بدء التثبيت المحلي دون شبكة داخل البيئة المعزولة...",
                "• Starting local installation without network inside the isolated environment…");
        put("step_installing_item_prefix", "تثبيت (", "Installing (");
        put("log_install_item_failed_prefix", "• فشل تثبيت ", "• Failed to install ");
        put("log_unpacked_registered_prefix", "• تم فك وتسجيل ", "• Unpacked and registered ");
        put("log_pkg_suffix_dot", " حزمة.", " package(s).");
        put("log_still_missing_prefix", "• ما زال ناقصاً بعد التثبيت: ", "• Still missing after installation: ");
        put("step_https_certs", "تجهيز شهادات HTTPS", "Preparing HTTPS certificates");
        put("log_direct_connect_failed_prefix", "• تعذر الاتصال المباشر بـ ", "• Direct connection failed to ");
        put("log_direct_connect_failed_suffix", "، المحاولة عبر جسر الشبكة", ", trying via the network bridge");
        put("err_download_label_failed_prefix", "تعذر تحميل ", "Could not download ");
        put("step_downloading_label_prefix", "تحميل ", "Downloading ");
        put("err_download_incomplete_prefix", "التحميل غير مكتمل: ", "Download incomplete: ");
        put("log_proot_check_prefix", "• فحص proot ", "• Checking proot ");
        put("text_supported", "مدعوم", "Supported");
        put("step_retry_prefix", "إعادة محاولة (", "Retrying (");
        put("step_installing_pkgs_prefix", "تثبيت الحزم (", "Installing packages (");
        put("step_downloading_pkgs_prefix", "تحميل الحزم (", "Downloading packages (");
        put("log_last_apk_output_prefix", "• آخر مخرجات apk (رمز الخروج ", "• Last apk output (exit code ");

        // ───────── تحديث التطبيق (UpdateChecker) ─────────
        put("btn_app_update", "تحديث التطبيق", "App Update");
        put("toast_checking_update", "جارٍ التحقق من التحديثات...", "Checking for updates…");
        put("toast_up_to_date", "تطبيقك محدَّث إلى آخر إصدار", "You're using the latest version");
        put("update_dialog_title", "يتوفر إصدار جديد", "An update is available");
        put("update_dialog_install", "تثبيت", "Install");
        put("toast_update_check_failed_prefix", "تعذر التحقق من التحديث: ", "Could not check for updates: ");
        put("toast_allow_unknown_sources", "فعّل خيار «السماح بتثبيت التطبيقات» لهذا التطبيق ثم أعد المحاولة",
                "Enable \"Allow app installs\" for this source, then try again");
        put("toast_install_open_failed", "تعذّر فتح شاشة التثبيت", "Could not open the install screen");

        // ───────── الجلسات (السكربتات العاملة) ─────────
        put("sessions_title", "السكربتات العاملة", "Running scripts");
        put("sessions_stop_all", "إيقاف الكل", "Stop all");
        put("sessions_clear_done", "مسح المنتهية", "Clear finished");
        put("sess_instance", "نسخة ", "Copy ");
        put("sess_dismiss", "إزالة", "Dismiss");
        put("running_badge_prefix", "● يعمل ×", "● Running ×");
        put("dup_title", "السكربت يعمل بالفعل", "Script is already running");
        put("dup_msg_a", "هناك نسخة أخرى من «", "Another copy of \"");
        put("dup_msg_b", "» تعمل الآن (عددها: ", "\" is already running (count: ");
        put("dup_msg_c", ").\nما الذي تريد فعله؟", ").\nWhat would you like to do?");
        put("dup_open", "فتح الشغّالة", "Open running");
        put("dup_new", "تشغيل نسخة أخرى", "Run another copy");
        put("toast_keeps_running", "السكربت يواصل العمل في الخلفية — تجده ضمن «السكربتات العاملة»", "Script keeps running — find it under \"Running scripts\"");
        put("notif_title_prefix", "simpleTR — ", "simpleTR — ");
        put("notif_title_suffix", " سكربت قيد التشغيل", " script(s) running");
        put("notif_text", "اضغط للعودة إلى التطبيق", "Tap to return to the app");

        // ───────── التحديث المحسّن ─────────
        put("err_pkg_truncated", "حزمة مقطوعة: ", "Truncated package: ");
        put("err_pkg_incomplete", "بيانات الحزمة ناقصة: ", "Package data incomplete: ");
        put("err_header_big", "ترويسة كبيرة جداً", "Header too large");
        put("err_pkg_truncated_plain", "حزمة مقطوعة", "Truncated package");
        put("upd_ver_current", "الإصدار الحالي: ", "Current version: ");
        put("upd_ver_new", "الإصدار الجديد: ", "New version: ");
        put("upd_now", "تحديث الآن", "Update now");
        put("upd_downloading", "جارٍ تنزيل التحديث", "Downloading update");
        put("upd_verify_failed", "الملف المُنزَّل غير صالح", "The downloaded file is invalid");
        put("upd_not_same_app", "الملف المُنزَّل لتطبيق مختلف", "The downloaded file belongs to a different app");
        put("upd_cancelled", "أُلغي التنزيل", "Download cancelled");
        put("upd_ready_installing", "اكتمل التنزيل، جارٍ فتح شاشة التثبيت", "Download complete — opening installer");
    }
}
