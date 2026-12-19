package com.example.ui.theme

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.remember
import com.example.domain.models.AppLanguage

@Immutable
interface AppStrings {
    val appTitle: String
    val chairmanRole: String
    val tabAgent: String
    val tabWork: String
    val tabTeam: String
    val tabLibrary: String
    val tabRuntime: String
    val tabCommand: String
    val tabProjects: String
    val tabCompany: String
    val tabMeetings: String
    val tabFiles: String
    val tabSettings: String
    val loadingLabel: String
    val retryLabel: String
    val errorDefaultTitle: String
    val commandEmptyTitle: String
    val commandEmptySubtitle: String
    val projectsEmptyTitle: String
    val projectsEmptySubtitle: String
    val companyEmptyTitle: String
    val companyEmptySubtitle: String
    val meetingsEmptyTitle: String
    val meetingsEmptySubtitle: String
    val filesEmptyTitle: String
    val filesEmptySubtitle: String
    val settingsTitle: String
    val settingsLanguageTitle: String
    val settingsLanguageSubtitle: String
    val settingsThemeTitle: String
    val settingsThemeDark: String
    val settingsThemeLight: String
    val settingsThemeSystem: String
    val settingsVaultTitle: String
    val settingsVaultSubtitle: String
    val settingsDbStatusTitle: String
    val settingsDbStatusOk: String
    val languageArabic: String
    val languageEnglish: String
    val addProviderBtn: String
    val openPlaygroundBtn: String
    val noProvidersTitle: String
    val noProvidersSubtitle: String
    val defaultModelLabel: String
    val utilityModelLabel: String
    val totalSpendLabel: String
    val testConnectionBtn: String
    val modelsBtn: String
    val editBtn: String
    val deleteBtn: String
    val saveBtn: String
    val cancelBtn: String
    val closeBtn: String
    val fetchModelsBtn: String
    val addModelBtn: String
    val providerNameLabel: String
    val baseUrlLabel: String
    val apiKeyLabel: String
    val apiKeySavedHint: String
    val initialModelLabel: String
    val enabledLabel: String
    val cleartextWarningText: String
    val cleartextBlockedText: String
    val setDefaultBtn: String
    val setUtilityBtn: String
    val playgroundTitle: String
    val playgroundEmptyHint: String
    val playgroundInputHint: String
    val playgroundSendBtn: String
    val playgroundStopBtn: String
    val playgroundAttachImage: String
    val playgroundClearBtn: String
    val playgroundNoProviderHint: String
    val playgroundTokensLabel: String
    val estimatedTag: String
    // Phase 2 — Company Structure
    val companyTitle: String
    val orgChartTab: String
    val departmentsTab: String
    val filterAll: String
    val filterActive: String
    val filterDormant: String
    val filterFired: String
    val hireBtn: String
    val mergeDeptsBtn: String
    val handbookBtn: String
    val handbookTitle: String
    val handbookResetBtn: String
    val charterLabel: String
    val kpisLabel: String
    val headLabel: String
    val dmChatBtn: String
    val activateBtn: String
    val setDormantBtn: String
    val moveDeptBtn: String
    val fireBtn: String
    val restoreBtn: String
    val primaryModelLabel: String
    val fallbackModelLabel: String
    val temperatureLabel: String
    val allowedToolsLabel: String
    val expertiseLabel: String
    val rolePromptLabel: String
    val regeneratePromptBtn: String
    val companyDefaultOption: String
    val noFallbackOption: String
    val dmEmptyHint: String
    val dmInputHint: String
    // Phase 3A & 3B — Command, Plan Review, Kanban, DAG, Change Requests
    val commandVoiceDesc: String
    val commandAttachDesc: String
    val commandClarifyingTitle: String
    val commandAnswerHint: String
    val commandSubmitAnswersBtn: String
    val commandRunRoutingBtn: String
    val commandObjectiveLabel: String
    val commandDeliverablesLabel: String
    val planTabPlan: String
    val planTabKanban: String
    val planTabDependencies: String
    val planTabChangeRequests: String
    val planGenerateBtn: String
    val planRegenerateBtn: String
    val planLockBtn: String
    val planRejectBtn: String
    val planLockedBadge: String
    val planAutoApproveLabel: String
    val planSummaryTitle: String
    val planCostEstimateLabel: String
    val planBudgetCapLabel: String
    val planBudgetOverrunWarning: String
    val planOwnerLabel: String
    val planReviewerLabel: String
    val planRiskLabel: String
    val planCriteriaLabel: String
    val planEditTaskTitle: String
    val planTitleLabel: String
    val planDescriptionLabel: String
    val planRejectReasonTitle: String
    val planRejectReasonHint: String
    val planDepsWaveLabel: String
    val planDepsDependsOnLabel: String
    val planDepsNoEdges: String
    val crNewBtn: String
    val crSubmitTitle: String
    val crDescLabel: String
    val crImpactLabel: String
    val crApproveBtn: String
    val crRejectBtn: String
    val crEmptyLabel: String
    val crRequiresLockHint: String
    val approvalsHistoryTitle: String
    // Phase 4A — Scheduler & Execution Controls
    val execRunBtn: String
    val execPauseBtn: String
    val execResumeBtn: String
    val execStopBtn: String
    val taskBlockedLabel: String
    val taskUnblockRetryBtn: String
    // Phase 4B — Tools & Task Result
    val taskResultTitle: String
    val viewResultBtn: String
    val sourcesSectionLabel: String
    val toolTraceSectionLabel: String
    val outputTemplateSectionLabel: String
    val noResultYetHint: String
    val searchSettingsTitle: String
    val searchSettingsSubtitle: String
    val searchKeyLabel: String
    val allowPrivateUrlsLabel: String
    val kbTitle: String
    val kbSubtitle: String
    val kbUploadBtn: String
    val kbSearchHint: String
    // Phase 5B — Review Chain & Delivery
    val deliveryTitle: String
    val openDeliveryBtn: String
    val runFinalQaBtn: String
    val signOffApproveBtn: String
    val signOffRejectBtn: String
    val archiveProjectBtn: String
    val execSummaryTitle: String
    val finalQaReviewsTitle: String
    val verifiedDeliverablesTitle: String
    val awaitingSignOffBanner: String
    val deliveredBanner: String
    // Phase 6 — Collaboration & Meetings
    val meetingsTabMeetings: String
    val meetingsTabChannels: String
    val meetingsTabOpsRoom: String
    val startMeetingBtn: String
    val meetingTypeLabel: String
    val meetingAgendaLabel: String
    val meetingParticipantsLabel: String
    val meetingCompactionTitle: String
    val meetingVotesTitle: String
    val meetingMinutesTitle: String
    val meetingInterjectHint: String
    val meetingInterjectBtn: String
    val meetingConvertActionsBtn: String
    val channelInputHint: String
    val quickDmLabel: String
    val opsRoomEmptyHint: String
    // Phase 7 & 8 — Background Work, Limits, Portability, Audit, Biometrics & Demo
    val backBtn: String
    val limitsCardTitle: String
    val limitsCardSubtitle: String
    val limitConcurrentTasksLabel: String
    val limitMaxStepsLabel: String
    val limitMaxMeetingRoundsLabel: String
    val limitProjectBudgetLabel: String
    val limitEmployeeBudgetLabel: String
    val limitReworkMaxLabel: String
    val saveLimitsBtn: String
    val companyPausedLabel: String
    val companyPausedSubtitle: String
    val securityPortabilityTitle: String
    val securityPortabilitySubtitle: String
    val notificationsPermLabel: String
    val grantNotificationsBtn: String
    val biometricLockLabel: String
    val biometricLockSubtitle: String
    val biometricUnlockTitle: String
    val biometricUnlockBtn: String
    val openAuditDashboardBtn: String
    val exportCompanyZipBtn: String
    val importCompanyZipBtn: String
    val keysExcludedNote: String
    val auditAndUsageTitle: String
    val auditTabLogs: String
    val usageTabCost: String
    val auditSearchHint: String
    val auditEmptyHint: String
    val usageByProjectTitle: String
    val usageByProviderTitle: String
    val usageByEmployeeTitle: String
    val runDemoProjectBtn: String
    // Gap-Closure Completion — Command Priority/Deadline/Approvals, Timeline, Workload & Export
    val commandPriorityLabel: String
    val commandDeadlineHint: String
    val commandApprovalsBannerTitle: String
    val commandReviewInProjectsBtn: String
    val planTabTimeline: String
    val workloadPerfTitle: String
    val workloadActiveTasksLabel: String
    val workloadDoneTasksLabel: String
    val workloadAvgScoreLabel: String
    val workloadTotalSpendLabel: String
    val exportFileBtn: String
    // Phase 3 — Routing, Circuit Breaker, Live Switching & Undo
    val routingQuickSwitchTitle: String
    val routingNoDefaultModel: String
    val routingHealthBtn: String
    val undoLabel: String
    val routingProfileLabel: String
    val routingScopeLabel: String
    val routingScopeDefault: String
    val routingScopeUtility: String
    val routingScopeDepartment: String
    val routingScopeSpecialist: String
    val routingScopeProject: String
    val routingNoModelsHint: String
    val routingBulkApplyAllBtn: String
    val routingBulkApplyDeptBtn: String
    val routingResetOverridesBtn: String
    val routingScreenTitle: String
    val routingCircuitsAndRateTitle: String
    val routingResetAllCircuitsBtn: String
    val routingMaxConcurrentLabel: String
    val routingMinIntervalLabel: String
    val routingResetCircuitBtn: String
    val routingScopeOverridesTitle: String
    val routingNoOverridesHint: String
    val routingChipDesc: String
    // Phase 4 — Autonomous Execution, Spend Caps & Calibrated Review Thresholds
    val limitPerTaskBudgetLabel: String
    val limitDailySpendCapLabel: String
    val budgetCapsEnabledLabel: String
    val totalTokensLabel: String
    val autoApprovePlansSettingLabel: String
    val requireFinalSignOffLabel: String
    val reviewPassAvgLabel: String
    val reviewPassMinLabel: String
    // Phase H7 — Hermes Brain, Live Operations, Skills, Automations, MCP, SAF, Termux & Telegram
    val tabOperations: String
    val operationsTitle: String
    val operationsSubtitle: String
    val operationsEmptyTitle: String
    val operationsEmptySubtitle: String
    val operationsRunningNowLabel: String
    val operationsPendingApprovalsTitle: String
    val operationsClearBtn: String
    val operationsSearchHint: String
    val operationsMemorySummaryTitle: String
    val skillsTitle: String
    val skillsSubtitle: String
    val skillsEmptyTitle: String
    val skillsEmptySubtitle: String
    val skillsAddBtn: String
    val skillsImportBtn: String
    val skillsExportBtn: String
    val skillsNameLabel: String
    val skillsDescLabel: String
    val skillsCategoryLabel: String
    val skillsBodyLabel: String
    val automationsTitle: String
    val automationsSubtitle: String
    val automationsEmptyTitle: String
    val automationsEmptySubtitle: String
    val automationsTabJobs: String
    val automationsTabRuns: String
    val automationsAddBtn: String
    val automationsRunNowBtn: String
    val automationsPromptLabel: String
    val automationsIntervalLabel: String
    val automationsDeliveryLabel: String
    val hermesSettingsTitle: String
    val hermesSettingsSubtitle: String
    val hermesBrainEnabledLabel: String
    val hermesSkillsEnabledLabel: String
    val hermesAutoSkillLabel: String
    val hermesMemoryNudgeLabel: String
    val hermesOpenSkillsBtn: String
    val hermesOpenAutomationsBtn: String
    val hermesOpenOperationsBtn: String
    val hermesFoldersTitle: String
    val hermesFoldersSubtitle: String
    val hermesMountFolderBtn: String
    val hermesMountReadOnlyLabel: String
    val hermesMcpTitle: String
    val hermesMcpSubtitle: String
    val hermesAddMcpBtn: String
    val hermesSyncMcpBtn: String
    val hermesTermuxTitle: String
    val hermesTermuxSubtitle: String
    val hermesTermuxEnableLabel: String
    val hermesTermuxRequireApprovalLabel: String
    val hermesTermuxModeLabel: String
    val hermesBridgeUrlLabel: String
    val hermesAllowlistLabel: String
    val hermesCopySetupBtn: String
    val hermesTestBridgeBtn: String
    val hermesTelegramTitle: String
    val hermesTelegramSubtitle: String
    val hermesTelegramEnableLabel: String
    val hermesTelegramChatsLabel: String
    val hermesTelegramTestBtn: String
    val hermesTelegramPollBtn: String
    val terminalTitle: String
    val terminalSubtitle: String
    val terminalOpenBtn: String
    val terminalRunBtn: String
    val terminalClearBtn: String
    val terminalHint: String
    val terminalEmptyHint: String
    // Phase 1 v2 — Multi-key Vault, Pricing Safety & Capabilities
    val manageKeysBtn: String
    val keyPoolDialogTitle: String
    val keyLabelInputLabel: String
    val addKeyToPoolBtn: String
    val nvidiaKeyPrefixHint: String
    val fallbackInPriceLabel: String
    val fallbackOutPriceLabel: String
    val probeWithVisionBtn: String
    val estimatedPricingBadge: String
}

private object ArabicStrings : AppStrings {
    override val appTitle = "شركة الذكاء الاصطناعي"
    override val chairmanRole = "رئيس مجلس الإدارة"
    override val tabAgent = "الوكيل"
    override val tabWork = "العمل"
    override val tabTeam = "الفريق"
    override val tabLibrary = "المكتبة"
    override val tabRuntime = "التشغيل"
    override val tabCommand = "القيادة"
    override val tabProjects = "المشاريع"
    override val tabCompany = "الشركة"
    override val tabMeetings = "الاجتماعات"
    override val tabFiles = "الملفات"
    override val tabSettings = "الإعدادات"
    override val loadingLabel = "جاري التحميل..."
    override val retryLabel = "إعادة المحاولة"
    override val errorDefaultTitle = "حدث خطأ غير متوقع"
    override val commandEmptyTitle = "مقر القيادة التنفيذية"
    override val commandEmptySubtitle = "أرسل طلبك بالنص أو الصوت أو الملفات لتبدأ الشركة بالتخطيط والتنفيذ."
    override val projectsEmptyTitle = "لا توجد مشاريع نشطة"
    override val projectsEmptySubtitle = "ستظهر هنا لوحة المهام والاعتماديات والميزانية بمجرد إطلاق أول مشروع."
    override val companyEmptyTitle = "الهيكل التنظيمي قيد التجهيز"
    override val companyEmptySubtitle = "سيتم تهيئة الأقسام الثمانية والموظفين والكتيب التنظيمي في المرحلة القادمة."
    override val meetingsEmptyTitle = "لا توجد اجتماعات بعد"
    override val meetingsEmptySubtitle = "ستُعقد هنا جلسات النقاش والتصويت وتلخيص المحاضر مع إمكانية تدخل الرئيس."
    override val filesEmptyTitle = "مساحة الملفات فارغة"
    override val filesEmptySubtitle = "ستُحفظ هنا المخرجات الموثقة وإصداراتها للمعاينة والتصدير والمشاركة."
    override val settingsTitle = "الإعدادات ولوحة المفاتيح"
    override val settingsLanguageTitle = "لغة الواجهة والاتجاه"
    override val settingsLanguageSubtitle = "التبديل الفوري بين العربية (RTL) والإنجليزية (LTR)"
    override val settingsThemeTitle = "المظهر العام"
    override val settingsThemeDark = "داكن"
    override val settingsThemeLight = "فاتح"
    override val settingsThemeSystem = "النظام"
    override val settingsVaultTitle = "لوحة المزودين ومفاتيح API"
    override val settingsVaultSubtitle = "أضف مفاتيح متعددة لـ OpenRouter وGroq وDeepSeek وOllama وأي مزود خارجي"
    override val settingsDbStatusTitle = "قاعدة البيانات المحلية (Room)"
    override val settingsDbStatusOk = "متصلة ومحفوظة محلياً"
    override val languageArabic = "العربية"
    override val languageEnglish = "English"
    override val addProviderBtn = "إضافة مزود / مفتاح"
    override val openPlaygroundBtn = "تجربة المحادثة (Playground)"
    override val noProvidersTitle = "لا توجد مفاتيح API مضافة بعد"
    override val noProvidersSubtitle = "أضف مفتاح مزود OpenAI أو Anthropic أو Gemini أو OpenAI-compatible لبدء اختبار البث المباشر."
    override val defaultModelLabel = "النموذج الافتراضي"
    override val utilityModelLabel = "النموذج المساعد (Utility)"
    override val totalSpendLabel = "إجمالي الإنفاق"
    override val testConnectionBtn = "اختبار الاتصال"
    override val modelsBtn = "النماذج"
    override val editBtn = "تعديل"
    override val deleteBtn = "حذف"
    override val saveBtn = "حفظ"
    override val cancelBtn = "إلغاء"
    override val closeBtn = "إغلاق"
    override val fetchModelsBtn = "جلب النماذج"
    override val addModelBtn = "إضافة نموذج"
    override val providerNameLabel = "اسم المزود (مثال: OpenRouter عملي)"
    override val baseUrlLabel = "رابط الخادم (Base URL)"
    override val apiKeyLabel = "مفتاح API (يُشفر بـ Keystore)"
    override val apiKeySavedHint = "اتركه فارغاً للإبقاء على المفتاح المشفر الحالي"
    override val initialModelLabel = "معرّف نموذج أولي (اختياري)"
    override val enabledLabel = "مفعّل"
    override val cleartextWarningText = "تحذير: اتصال HTTP غير مشفر مسموح فقط للخوادم المحلية/الشبكة الداخلية."
    override val cleartextBlockedText = "ممنوع: الخوادم العامة يجب أن تستخدم https:// فقط."
    override val setDefaultBtn = "تعيين افتراضي"
    override val setUtilityBtn = "تعيين مساعد"
    override val playgroundTitle = "ساحة اختبار النماذج (Playground)"
    override val playgroundEmptyHint = "اختر مزوداً ونموذجاً ثم أرسل رسالة لاختبار البث الفوري والرموز والتكلفة."
    override val playgroundInputHint = "اكتب رسالتك لاختبار المزود..."
    override val playgroundSendBtn = "إرسال"
    override val playgroundStopBtn = "إيقاف"
    override val playgroundAttachImage = "إرفاق صورة"
    override val playgroundClearBtn = "مسح المحادثة"
    override val playgroundNoProviderHint = "أضف وفعّل مزود LLM أولاً من لوحة المزودين."
    override val playgroundTokensLabel = "الرموز والتكلفة"
    override val estimatedTag = "تقديري"
    override val companyTitle = "الهيكل التنظيمي والشركة"
    override val orgChartTab = "الهيكل الشجري"
    override val departmentsTab = "الأقسام"
    override val filterAll = "الكل"
    override val filterActive = "نشط"
    override val filterDormant = "خامل"
    override val filterFired = "مفصول"
    override val hireBtn = "توظيف مختص"
    override val mergeDeptsBtn = "دمج أقسام"
    override val handbookBtn = "دليل الشركة"
    override val handbookTitle = "محرر دليل الشركة (Handbook)"
    override val handbookResetBtn = "استعادة الافتراضي"
    override val charterLabel = "الميثاق"
    override val kpisLabel = "مؤشرات الأداء (KPIs)"
    override val headLabel = "رئيس القسم"
    override val dmChatBtn = "محادثة مباشرة (DM)"
    override val activateBtn = "تفعيل"
    override val setDormantBtn = "تعطيل (خامل)"
    override val moveDeptBtn = "نقل قسم"
    override val fireBtn = "إنهاء خدمة"
    override val restoreBtn = "إعادة للخدمة"
    override val primaryModelLabel = "النموذج الأساسي"
    override val fallbackModelLabel = "النموذج الاحتياطي (Fallback)"
    override val temperatureLabel = "درجة الإبداع (Temperature)"
    override val allowedToolsLabel = "الأدوات المسموحة"
    override val expertiseLabel = "الخبرات والمهارات"
    override val rolePromptLabel = "تعليمات الدور (Appendix B)"
    override val regeneratePromptBtn = "توليد قالب Appendix B"
    override val companyDefaultOption = "الافتراضي العام للشركة"
    override val noFallbackOption = "بدون نموذج احتياطي خاص"
    override val dmEmptyHint = "ابدأ محادثة فردية مباشرة مع هذا المختص بصفته الوظيفية وبأدواته وصلاحياته."
    override val dmInputHint = "اكتب رسالتك للموظف..."
    override val commandVoiceDesc = "إدخال صوتي"
    override val commandAttachDesc = "إرفاق ملف"
    override val commandClarifyingTitle = "أسئلة توضيحية من المدير التنفيذي (مطلوبة):"
    override val commandAnswerHint = "إجابتك"
    override val commandSubmitAnswersBtn = "إرسال الإجابات للمدير التنفيذي"
    override val commandRunRoutingBtn = "تشغيل توجيه الأقسام (COO)"
    override val commandObjectiveLabel = "الهدف"
    override val commandDeliverablesLabel = "المخرجات"
    override val planTabPlan = "الخطة"
    override val planTabKanban = "لوحة كانبان"
    override val planTabDependencies = "الاعتماديات"
    override val planTabChangeRequests = "طلبات التغيير"
    override val planGenerateBtn = "توليد خطة PMO"
    override val planRegenerateBtn = "إعادة توليد الخطة"
    override val planLockBtn = "اعتماد وقفل الخطة"
    override val planRejectBtn = "رفض الخطة"
    override val planLockedBadge = "مقفولة"
    override val planAutoApproveLabel = "موافقة تلقائية على الخطط"
    override val planSummaryTitle = "ملخص خطة مدير البرامج (PMO)"
    override val planCostEstimateLabel = "التكلفة التقديرية"
    override val planBudgetCapLabel = "سقف الميزانية"
    override val planBudgetOverrunWarning = "تحذير: التكلفة التقديرية تتجاوز سقف الميزانية"
    override val planOwnerLabel = "المسؤول"
    override val planReviewerLabel = "المراجع"
    override val planRiskLabel = "المخاطرة"
    override val planCriteriaLabel = "معيار القبول"
    override val planEditTaskTitle = "تعديل المهمة وتعيين المسؤولين"
    override val planTitleLabel = "عنوان المهمة"
    override val planDescriptionLabel = "الوصف"
    override val planRejectReasonTitle = "سبب رفض الخطة"
    override val planRejectReasonHint = "اكتب التعديلات المطلوبة..."
    override val planDepsWaveLabel = "موجة التنفيذ"
    override val planDepsDependsOnLabel = "تعتمد على"
    override val planDepsNoEdges = "لا توجد اعتماديات مسجلة بين المهام."
    override val crNewBtn = "طلب تغيير جديد"
    override val crSubmitTitle = "تقديم طلب تغيير بعد قفل الخطة"
    override val crDescLabel = "وصف التغيير المطلوب"
    override val crImpactLabel = "تقييم الأثر والنطاق"
    override val crApproveBtn = "موافقة"
    override val crRejectBtn = "رفض"
    override val crEmptyLabel = "لا توجد طلبات تغيير لهذا المشروع بعد."
    override val crRequiresLockHint = "طلبات التغيير تُفعَّل بعد اعتماد وقفل الخطة."
    override val approvalsHistoryTitle = "سجل الموافقات"
    override val execRunBtn = "تشغيل الجدولة (DAG)"
    override val execPauseBtn = "إيقاف مؤقت"
    override val execResumeBtn = "استئناف"
    override val execStopBtn = "إيقاف نهائي"
    override val taskBlockedLabel = "مهمة معلقة (Blocked)"
    override val taskUnblockRetryBtn = "فك الحظر وإعادة المحاولة"
    override val taskResultTitle = "نتيجة المهمة وسجل الأدوات"
    override val viewResultBtn = "عرض النتيجة والأدوات"
    override val sourcesSectionLabel = "المصادر والروابط"
    override val toolTraceSectionLabel = "سجل تنفيذ الأدوات (Tool Trace)"
    override val outputTemplateSectionLabel = "المخرج المنظم"
    override val noResultYetHint = "لم ينتج عن هذه المهمة مخرج نهائي بعد."
    override val searchSettingsTitle = "مفتاح البحث على الويب (Web Search)"
    override val searchSettingsSubtitle = "اختر Tavily أو Brave أو Serper لتفعيل بحث الويب الحقيقي للوكلاء"
    override val searchKeyLabel = "مفتاح البحث (يُحفظ مشفراً)"
    override val allowPrivateUrlsLabel = "السماح بقراءة روابط الشبكة المحلية (LAN/Localhost)"
    override val kbTitle = "قاعدة المعرفة (Knowledge Base FTS4)"
    override val kbSubtitle = "ارفع مستندات ليبحث فيها الموظفون قبل الويب"
    override val kbUploadBtn = "رفع مستند نصي/مكتبي"
    override val kbSearchHint = "ابحث في قاعدة المعرفة..."
    override val deliveryTitle = "ملخص التسليم والاعتماد النهائي"
    override val openDeliveryBtn = "فتح التسليم والاعتماد"
    override val runFinalQaBtn = "تشغيل مراجعة الجودة النهائية (QA)"
    override val signOffApproveBtn = "اعتماد التسليم النهائي"
    override val signOffRejectBtn = "إرجاع للتعديل"
    override val archiveProjectBtn = "أرشفة المشروع"
    override val execSummaryTitle = "الملخص التنفيذي"
    override val finalQaReviewsTitle = "سجل مراجعات الجودة والمخاطر"
    override val verifiedDeliverablesTitle = "المخرجات الموثقة"
    override val awaitingSignOffBanner = "اكتملت مراجعة الجودة النهائية وبانتظار توقيع رئيس مجلس الإدارة."
    override val deliveredBanner = "تم تسليم المشروع واعتماده رسمياً."
    override val meetingsTabMeetings = "الاجتماعات"
    override val meetingsTabChannels = "القنوات والمحادثات"
    override val meetingsTabOpsRoom = "غرفة العمليات"
    override val startMeetingBtn = "بدء اجتماع جديد"
    override val meetingTypeLabel = "نوع الاجتماع"
    override val meetingAgendaLabel = "جدول الأعمال"
    override val meetingParticipantsLabel = "المشاركون (3-6 موظفين نشطين)"
    override val meetingCompactionTitle = "ملخص الجولات المضغوط (Utility)"
    override val meetingVotesTitle = "سجل التصويت"
    override val meetingMinutesTitle = "محضر الاجتماع وبنود العمل"
    override val meetingInterjectHint = "تدخل رئيس مجلس الإدارة (يغيّر المسار فوراً)..."
    override val meetingInterjectBtn = "إرسال وتوجيه الفريق"
    override val meetingConvertActionsBtn = "تحويل البنود لمهام / طلب تغيير"
    override val channelInputHint = "راسل قناة القسم..."
    override val quickDmLabel = "محادثة فردية سريعة (DM)"
    override val opsRoomEmptyHint = "غرفة العمليات جاهزة لرصد الإشعارات، التصعيدات، وحالة المهام."
    override val backBtn = "رجوع"
    override val limitsCardTitle = "حدود التشغيل والميزانية"
    override val limitsCardSubtitle = "تحكم في التوازي، خطوات الوكيل، جولات الاجتماع، وسقوف الصرف"
    override val limitConcurrentTasksLabel = "أقصى مهام متزامنة"
    override val limitMaxStepsLabel = "أقصى خطوات للمهمة"
    override val limitMaxMeetingRoundsLabel = "أقصى جولات للاجتماع"
    override val limitProjectBudgetLabel = "سقف ميزانية المشروع ($)"
    override val limitEmployeeBudgetLabel = "سقف الميزانية للموظف ($)"
    override val limitReworkMaxLabel = "أقصى مرات إعادة العمل"
    override val saveLimitsBtn = "حفظ الحدود"
    override val companyPausedLabel = "إيقاف مؤقت على مستوى الشركة"
    override val companyPausedSubtitle = "يوقف كل الجداول والوكلاء فوراً مع الحفاظ على الحالة في Room"
    override val securityPortabilityTitle = "الأمان، الإشعارات، السجل والنسخ المحمول"
    override val securityPortabilitySubtitle = "قفل البصمة، سجل التدقيق والتكاليف، وتصدير/استيراد الشركة بصيغة ZIP"
    override val notificationsPermLabel = "إشعارات الموافقات والعمليات"
    override val grantNotificationsBtn = "تفعيل الإشعارات"
    override val biometricLockLabel = "قفل التطبيق بالبصمة / رمز الجهاز"
    override val biometricLockSubtitle = "حماية صلاحيات رئيس مجلس الإدارة والمفاتيح المشفرة"
    override val biometricUnlockTitle = "التطبيق مقفل ببصمة رئيس مجلس الإدارة"
    override val biometricUnlockBtn = "فتح القفل"
    override val openAuditDashboardBtn = "سجل التدقيق ولوحة التكاليف"
    override val exportCompanyZipBtn = "تصدير الشركة (.zip)"
    override val importCompanyZipBtn = "استيراد الشركة (.zip)"
    override val keysExcludedNote = "تنبيه أمني: ملف النسخ المحمول يستبعد جميع مفاتيح API والأسرار نهائياً."
    override val auditAndUsageTitle = "سجل التدقيق واستهلاك الميزانية"
    override val auditTabLogs = "سجل التدقيق"
    override val usageTabCost = "لوحة التكاليف"
    override val auditSearchHint = "ابحث في السجل أو الفاعل..."
    override val auditEmptyHint = "لا توجد أحداث مسجلة مطابقة للبحث."
    override val usageByProjectTitle = "الإنفاق حسب المشروع"
    override val usageByProviderTitle = "الإنفاق حسب المزود"
    override val usageByEmployeeTitle = "الإنفاق حسب المختص"
    override val runDemoProjectBtn = "تشغيل مشروع تجريبي متكامل"
    override val commandPriorityLabel = "الأولوية"
    override val commandDeadlineHint = "الموعد النهائي (اختياري، مثل 2026-12-30)"
    override val commandApprovalsBannerTitle = "موافقات معلّقة بانتظار قرارك"
    override val commandReviewInProjectsBtn = "مراجعة في المشاريع"
    override val planTabTimeline = "الجدول الزمني"
    override val workloadPerfTitle = "حجم العمل والأداء"
    override val workloadActiveTasksLabel = "مهام نشطة"
    override val workloadDoneTasksLabel = "مهام منجزة"
    override val workloadAvgScoreLabel = "متوسط التقييم"
    override val workloadTotalSpendLabel = "إجمالي التكلفة"
    override val exportFileBtn = "حفظ / تصدير"
    override val routingQuickSwitchTitle = "التبديل الفوري للمسار والنموذج"
    override val routingNoDefaultModel = "لم يُحدد نموذج افتراضي"
    override val routingHealthBtn = "صحة المسارات"
    override val undoLabel = "تراجع"
    override val routingProfileLabel = "ملف التوجيه (Profile)"
    override val routingScopeLabel = "نطاق التطبيق"
    override val routingScopeDefault = "الافتراضي"
    override val routingScopeUtility = "المساعد"
    override val routingScopeDepartment = "قسم"
    override val routingScopeSpecialist = "مختص"
    override val routingScopeProject = "مشروع"
    override val routingNoModelsHint = "لا توجد نماذج مضافة بعد. أضف أو اجلب النماذج من الإعدادات."
    override val routingBulkApplyAllBtn = "تطبيق على جميع النشطين"
    override val routingBulkApplyDeptBtn = "تطبيق على القسم"
    override val routingResetOverridesBtn = "تصفير التخصيصات"
    override val routingScreenTitle = "التوجيه وصحة الدوائر والحدود"
    override val routingCircuitsAndRateTitle = "قواطع الدوائر وحدود الطلب (Rate Limits)"
    override val routingResetAllCircuitsBtn = "إعادة ضبط الكل"
    override val routingMaxConcurrentLabel = "أقصى تزامن"
    override val routingMinIntervalLabel = "أقل فاصل (مللي ثانية)"
    override val routingResetCircuitBtn = "إعادة ضبط الدائرة"
    override val routingScopeOverridesTitle = "التخصيصات النشطة والتحكم الجماعي"
    override val routingNoOverridesHint = "لا توجد تخصيصات نشطة؛ الجميع يتبع النموذج الافتراضي أو ملف التوجيه."
    override val routingChipDesc = "تبديل النموذج النشط"
    override val limitPerTaskBudgetLabel = "سقف ميزانية المهمة ($)"
    override val limitDailySpendCapLabel = "سقف الإنفاق اليومي ($)"
    override val budgetCapsEnabledLabel = "تفعيل قيود وحدود التكلفة والميزانية (إلغاء = تشغيل مفتوح)"
    override val totalTokensLabel = "إجمالي التوكنز"
    override val autoApprovePlansSettingLabel = "اعتماد الخطط تلقائياً بدون إيقاف"
    override val requireFinalSignOffLabel = "طلب توقيع يدوي قبل التسليم النهائي"
    override val reviewPassAvgLabel = "متوسط نجاح المراجعة (5-9.5)"
    override val reviewPassMinLabel = "أدنى درجة للبعد (3-9)"
    override val tabOperations = "العمليات"
    override val operationsTitle = "وحدة العمليات الحية (Hermes)"
    override val operationsSubtitle = "متابعة خطوات الوكلاء، الأدوات، المهارات، الذاكرة، وموافقات تيرمكس والملفات لحظياً"
    override val operationsEmptyTitle = "لا توجد عمليات مسجلة بعد"
    override val operationsEmptySubtitle = "ستظهر هنا كل جولة وكيل، واستدعاء أداة، وتفعيل مهارة، وموافقة معلقة فور بدء العمل."
    override val operationsRunningNowLabel = "قيد التنفيذ الآن"
    override val operationsPendingApprovalsTitle = "موافقات معلّقة (تيرمكس / ملفات الهاتف / إجراءات خارجية)"
    override val operationsClearBtn = "مسح السجل"
    override val operationsSearchHint = "ابحث في العمليات والأدوات والمهارات..."
    override val operationsMemorySummaryTitle = "ذاكرة هيرمس وملف الرئيس"
    override val skillsTitle = "مهارات الشركة (SKILL.md)"
    override val skillsSubtitle = "قوالب خبرات متوافقة مع agentskills.io تتعلم تلقائياً وتُحقن في عقل الموظفين"
    override val skillsEmptyTitle = "لا توجد مهارات مضافة"
    override val skillsEmptySubtitle = "أضف مهارة يدوياً أو استورد ملف SKILL.md / ZIP أو دع الموظفين يستخلصونها تلقائياً."
    override val skillsAddBtn = "مهارة جديدة"
    override val skillsImportBtn = "استيراد (.md / .zip)"
    override val skillsExportBtn = "تصدير ZIP"
    override val skillsNameLabel = "اسم المهارة (إنجليزي بشرطات)"
    override val skillsDescLabel = "الوصف المختصر"
    override val skillsCategoryLabel = "التصنيف (research / finance / engineering / operations)"
    override val skillsBodyLabel = "محتوى المهارة (Markdown)"
    override val automationsTitle = "المهام المجدولة (Automations)"
    override val automationsSubtitle = "مهام خلفية عبر WorkManager تصمد بعد إعادة التشغيل مع تسليم مرن"
    override val automationsEmptyTitle = "لا توجد مهام مجدولة"
    override val automationsEmptySubtitle = "أنشئ مهمة دورية أو لمرة واحدة ليتم تنفيذها وتسليمها للإشعارات أو الملفات أو تيليجرام."
    override val automationsTabJobs = "الجداول"
    override val automationsTabRuns = "سجل التشغيل"
    override val automationsAddBtn = "جدولة مهمة"
    override val automationsRunNowBtn = "تشغيل الآن"
    override val automationsPromptLabel = "تعليمات المهمة (Prompt)"
    override val automationsIntervalLabel = "التكرار (بالساعات)"
    override val automationsDeliveryLabel = "قناة التسليم"
    override val hermesSettingsTitle = "عقل هيرمس (Hermes Brain) والقدرات المتكاملة"
    override val hermesSettingsSubtitle = "تفعيل المهارات، الذاكرة التراكمية، مجلدات الهاتف، خوادم MCP، تيرمكس، وجسر تيليجرام"
    override val hermesBrainEnabledLabel = "دمج عقل هيرمس في كل الموظفين"
    override val hermesSkillsEnabledLabel = "اختيار وحقن مهارات SKILL.md تلقائياً"
    override val hermesAutoSkillLabel = "استخلاص مهارات جديدة بعد المهام المعقدة"
    override val hermesMemoryNudgeLabel = "تحديث الذاكرة التراكمية وملف المستخدم دورياً"
    override val hermesOpenSkillsBtn = "إدارة المهارات"
    override val hermesOpenAutomationsBtn = "المهام المجدولة"
    override val hermesOpenOperationsBtn = "شاشة العمليات الحية"
    override val hermesFoldersTitle = "مجلدات الهاتف المصرح بها (SAF)"
    override val hermesFoldersSubtitle = "امنح الموظفين وصولاً آمناً إلى أي مجلد تختاره على ذاكرة الهاتف"
    override val hermesMountFolderBtn = "اختيار مجلد من الهاتف"
    override val hermesMountReadOnlyLabel = "ربط المجلد للقراءة فقط (Read-only)"
    override val hermesMcpTitle = "خوادم الأدوات السحابية (MCP HTTP/SSE)"
    override val hermesMcpSubtitle = "أضف خوادم MCP لمزامنة أدوات خارجية مباشرة مع سجل أدوات الموظفين"
    override val hermesAddMcpBtn = "إضافة خادم MCP"
    override val hermesSyncMcpBtn = "مزامنة الأدوات"
    override val hermesTermuxTitle = "جسر تيرمكس (Termux) وطرفية هيرمس"
    override val hermesTermuxSubtitle = "تنفيذ أوامر تيرمكس محلياً عبر RUN_COMMAND أو جسر HTTP بموافقة مسبقة"
    override val hermesTermuxEnableLabel = "تفعيل أداة termux.exec للموظفين"
    override val hermesTermuxRequireApprovalLabel = "طلب موافقة الرئيس قبل تنفيذ أي أمر تيرمكس"
    override val hermesTermuxModeLabel = "وضع التشغيل"
    override val hermesBridgeUrlLabel = "رابط جسر هيرمس HTTP"
    override val hermesAllowlistLabel = "البادئات المسموحة تلقائياً (Allowlist)"
    override val hermesCopySetupBtn = "نسخ أوامر تجهيز تيرمكس"
    override val hermesTestBridgeBtn = "فحص الاتصال / تيرمكس"
    override val hermesTelegramTitle = "جسر تيليجرام الاختياري (Paired Chats)"
    override val hermesTelegramSubtitle = "استلام وإرسال التنبيهات والتقارير للمحادثات المعتمدة فقط"
    override val hermesTelegramEnableLabel = "تفعيل جسر تيليجرام"
    override val hermesTelegramChatsLabel = "معرفات المحادثات المعتمدة (مفصولة بفاصلة)"
    override val hermesTelegramTestBtn = "اختبار البوت"
    override val hermesTelegramPollBtn = "سحب الرسائل الآن"
    override val terminalTitle = "محرر الأوامر والطرفية (Terminal)"
    override val terminalSubtitle = "تنفيذ أوامر محلية وعلى مجلدات الهاتف وجسر تيرمكس وهيرمس مباشرة"
    override val terminalOpenBtn = "محرر الأوامر"
    override val terminalRunBtn = "تشغيل"
    override val terminalClearBtn = "مسح الشاشة"
    override val terminalHint = "اكتب أمراً مثل: ls أو ls device أو python3 --version"
    override val terminalEmptyHint = "اكتب help لعرض الأوامر المحلية وملفات الهاتف، أو اختر Termux / HTTP Bridge لتشغيل أوامر النظام."
    override val manageKeysBtn = "المفاتيح"
    override val keyPoolDialogTitle = "مجمع مفاتيح API"
    override val keyLabelInputLabel = "تسمية المفتاح (مثال: احتياطي 1)"
    override val addKeyToPoolBtn = "إضافة مفتاح"
    override val nvidiaKeyPrefixHint = "ملاحظة: مفاتيح NVIDIA NIM السحابية يجب أن تبدأ بـ nvapi-"
    override val fallbackInPriceLabel = "سعر إدخال احتياطي ($/1M)"
    override val fallbackOutPriceLabel = "سعر إخراج احتياطي ($/1M)"
    override val probeWithVisionBtn = "فحص + الرؤية"
    override val estimatedPricingBadge = "تقديري"
}

private object EnglishStrings : AppStrings {
    override val appTitle = "AI Company"
    override val chairmanRole = "Chairman"
    override val tabAgent = "Agent"
    override val tabWork = "Work"
    override val tabTeam = "Team"
    override val tabLibrary = "Library"
    override val tabRuntime = "Runtime"
    override val tabCommand = "Command"
    override val tabProjects = "Projects"
    override val tabCompany = "Company"
    override val tabMeetings = "Meetings"
    override val tabFiles = "Files"
    override val tabSettings = "Settings"
    override val loadingLabel = "Loading..."
    override val retryLabel = "Retry"
    override val errorDefaultTitle = "Something went wrong"
    override val commandEmptyTitle = "Executive Command Desk"
    override val commandEmptySubtitle = "Submit a request via text, voice, or attachments to launch planning and execution."
    override val projectsEmptyTitle = "No active projects"
    override val projectsEmptySubtitle = "Kanban tasks, dependencies, and budget tracking will appear here once a project starts."
    override val companyEmptyTitle = "Organization Ready for Seeding"
    override val companyEmptySubtitle = "The 8 departments, 19 specialists, and Company Handbook will initialize in Phase 2."
    override val meetingsEmptyTitle = "No meetings recorded yet"
    override val meetingsEmptySubtitle = "Live multi-agent debates, votes, minutes, and Chairman interjections live here."
    override val filesEmptyTitle = "Workspace is empty"
    override val filesEmptySubtitle = "Validated deliverables and versioned project files will appear here for preview and export."
    override val settingsTitle = "Settings & API Key Hub"
    override val settingsLanguageTitle = "Language & Layout Direction"
    override val settingsLanguageSubtitle = "Switch live between Arabic (RTL) and English (LTR)"
    override val settingsThemeTitle = "Appearance Theme"
    override val settingsThemeDark = "Dark"
    override val settingsThemeLight = "Light"
    override val settingsThemeSystem = "System"
    override val settingsVaultTitle = "Centralized Provider & Key Dashboard"
    override val settingsVaultSubtitle = "Manage multiple keys across OpenRouter, Groq, DeepSeek, Ollama, and custom endpoints"
    override val settingsDbStatusTitle = "Local Persistence (Room)"
    override val settingsDbStatusOk = "Connected & persisted locally"
    override val languageArabic = "العربية"
    override val languageEnglish = "English"
    override val addProviderBtn = "Add Provider / Key"
    override val openPlaygroundBtn = "Open Playground Chat"
    override val noProvidersTitle = "No API providers configured yet"
    override val noProvidersSubtitle = "Add an OpenAI, Anthropic, Gemini, or OpenAI-compatible provider key to test live streaming."
    override val defaultModelLabel = "Default Model"
    override val utilityModelLabel = "Utility Model"
    override val totalSpendLabel = "Total Spend"
    override val testConnectionBtn = "Test Connection"
    override val modelsBtn = "Models"
    override val editBtn = "Edit"
    override val deleteBtn = "Delete"
    override val saveBtn = "Save"
    override val cancelBtn = "Cancel"
    override val closeBtn = "Close"
    override val fetchModelsBtn = "Fetch Models"
    override val addModelBtn = "Add Model"
    override val providerNameLabel = "Provider Name (e.g. OpenRouter Work)"
    override val baseUrlLabel = "Base URL"
    override val apiKeyLabel = "API Key (encrypted via Keystore)"
    override val apiKeySavedHint = "Leave blank to keep existing encrypted key"
    override val initialModelLabel = "Initial Model ID (optional)"
    override val enabledLabel = "Enabled"
    override val cleartextWarningText = "Warning: Cleartext http:// is allowed only for local/private LAN hosts."
    override val cleartextBlockedText = "Blocked: Public endpoints must use https://"
    override val setDefaultBtn = "Set Default"
    override val setUtilityBtn = "Set Utility"
    override val playgroundTitle = "Provider Playground Chat"
    override val playgroundEmptyHint = "Select a provider and model, then send a prompt to test streaming, tokens, and cost."
    override val playgroundInputHint = "Type a test prompt..."
    override val playgroundSendBtn = "Send"
    override val playgroundStopBtn = "Stop"
    override val playgroundAttachImage = "Attach Image"
    override val playgroundClearBtn = "Clear Chat"
    override val playgroundNoProviderHint = "Add and enable an LLM provider first from the Provider Dashboard."
    override val playgroundTokensLabel = "Tokens & Cost"
    override val estimatedTag = "estimated"
    override val companyTitle = "Company & Org Structure"
    override val orgChartTab = "Org Chart"
    override val departmentsTab = "Departments"
    override val filterAll = "All"
    override val filterActive = "Active"
    override val filterDormant = "Dormant"
    override val filterFired = "Fired"
    override val hireBtn = "Hire Specialist"
    override val mergeDeptsBtn = "Merge Depts"
    override val handbookBtn = "Handbook"
    override val handbookTitle = "Company Handbook Editor"
    override val handbookResetBtn = "Reset Default"
    override val charterLabel = "Charter"
    override val kpisLabel = "KPIs"
    override val headLabel = "Dept Head"
    override val dmChatBtn = "1-on-1 DM"
    override val activateBtn = "Activate"
    override val setDormantBtn = "Set Dormant"
    override val moveDeptBtn = "Move Dept"
    override val fireBtn = "Fire"
    override val restoreBtn = "Restore"
    override val primaryModelLabel = "Primary Model"
    override val fallbackModelLabel = "Fallback Model"
    override val temperatureLabel = "Temperature"
    override val allowedToolsLabel = "Allowed Tools"
    override val expertiseLabel = "Expertise & Standards"
    override val rolePromptLabel = "Role Prompt (Appendix B)"
    override val regeneratePromptBtn = "Regenerate Appendix B"
    override val companyDefaultOption = "Company Default Model"
    override val noFallbackOption = "No Dedicated Fallback"
    override val dmEmptyHint = "Start a 1-on-1 conversation in character using this specialist's assigned provider, model, and role boundaries."
    override val dmInputHint = "Message specialist..."
    override val commandVoiceDesc = "Voice Input"
    override val commandAttachDesc = "Attach File"
    override val commandClarifyingTitle = "CEO Clarifying Questions (Required):"
    override val commandAnswerHint = "Your answer"
    override val commandSubmitAnswersBtn = "Submit Clarifications to CEO"
    override val commandRunRoutingBtn = "Run COO Department Routing"
    override val commandObjectiveLabel = "Objective"
    override val commandDeliverablesLabel = "Deliverables"
    override val planTabPlan = "Plan"
    override val planTabKanban = "Kanban"
    override val planTabDependencies = "Dependencies"
    override val planTabChangeRequests = "Changes"
    override val planGenerateBtn = "Generate PMO Plan"
    override val planRegenerateBtn = "Regenerate Plan"
    override val planLockBtn = "Approve & Lock Plan"
    override val planRejectBtn = "Reject Plan"
    override val planLockedBadge = "LOCKED"
    override val planAutoApproveLabel = "Auto-approve plans"
    override val planSummaryTitle = "PMO Plan Summary"
    override val planCostEstimateLabel = "Estimated Cost"
    override val planBudgetCapLabel = "Budget Cap"
    override val planBudgetOverrunWarning = "Warning: Estimated cost exceeds budget cap"
    override val planOwnerLabel = "Owner"
    override val planReviewerLabel = "Reviewer"
    override val planRiskLabel = "Risk"
    override val planCriteriaLabel = "Acceptance Criteria"
    override val planEditTaskTitle = "Edit & Reassign Task"
    override val planTitleLabel = "Task Title"
    override val planDescriptionLabel = "Description"
    override val planRejectReasonTitle = "Reject Plan"
    override val planRejectReasonHint = "Reason or requested revisions..."
    override val planDepsWaveLabel = "Execution Wave"
    override val planDepsDependsOnLabel = "Depends on"
    override val planDepsNoEdges = "No inter-task dependencies defined."
    override val crNewBtn = "New Change Request"
    override val crSubmitTitle = "Submit Post-Lock Change Request"
    override val crDescLabel = "Requested Change Description"
    override val crImpactLabel = "Scope & Budget Impact Summary"
    override val crApproveBtn = "Approve"
    override val crRejectBtn = "Reject"
    override val crEmptyLabel = "No change requests recorded yet."
    override val crRequiresLockHint = "Change requests become available once the plan is locked."
    override val approvalsHistoryTitle = "Approvals Log"
    override val execRunBtn = "Run DAG Execution"
    override val execPauseBtn = "Pause"
    override val execResumeBtn = "Resume"
    override val execStopBtn = "Stop"
    override val taskBlockedLabel = "Blocked"
    override val taskUnblockRetryBtn = "Unblock & Retry"
    override val taskResultTitle = "Task Result & Tool Trace"
    override val viewResultBtn = "View Result & Trace"
    override val sourcesSectionLabel = "Sources & URLs"
    override val toolTraceSectionLabel = "Tool Execution Trace"
    override val outputTemplateSectionLabel = "Structured Deliverable"
    override val noResultYetHint = "This task has not produced a final output yet."
    override val searchSettingsTitle = "Web Search API Configuration"
    override val searchSettingsSubtitle = "Configure Tavily, Brave, or Serper for real web search tools"
    override val searchKeyLabel = "Search API Key (encrypted)"
    override val allowPrivateUrlsLabel = "Allow private/LAN URLs in web.read"
    override val kbTitle = "Knowledge Base (FTS4)"
    override val kbSubtitle = "Upload company documents chunked & indexed for agents"
    override val kbUploadBtn = "Upload Document"
    override val kbSearchHint = "Search knowledge base..."
    override val deliveryTitle = "Final Delivery & Sign-Off"
    override val openDeliveryBtn = "Delivery & Sign-Off"
    override val runFinalQaBtn = "Run Final QA Review"
    override val signOffApproveBtn = "Approve & Deliver"
    override val signOffRejectBtn = "Request Revisions"
    override val archiveProjectBtn = "Archive Project"
    override val execSummaryTitle = "Executive Summary"
    override val finalQaReviewsTitle = "Quality & Risk Review Trail"
    override val verifiedDeliverablesTitle = "Verified Deliverables"
    override val awaitingSignOffBanner = "Final QA passed! Awaiting Chairman Sign-Off."
    override val deliveredBanner = "Project officially delivered and signed off."
    override val meetingsTabMeetings = "Meetings"
    override val meetingsTabChannels = "Channels"
    override val meetingsTabOpsRoom = "Ops Room"
    override val startMeetingBtn = "Start Meeting"
    override val meetingTypeLabel = "Meeting Type"
    override val meetingAgendaLabel = "Agenda"
    override val meetingParticipantsLabel = "Participants (3–6 Active)"
    override val meetingCompactionTitle = "Compacted Round Summary"
    override val meetingVotesTitle = "Structured Votes"
    override val meetingMinutesTitle = "Minutes & Action Items"
    override val meetingInterjectHint = "Chairman interjection (adapts team direction)..."
    override val meetingInterjectBtn = "Interject & Adapt"
    override val meetingConvertActionsBtn = "Convert Action Items to Tasks / CR"
    override val channelInputHint = "Message department channel..."
    override val quickDmLabel = "Quick 1-on-1 DM"
    override val opsRoomEmptyHint = "Operations Room live feed will display escalations, QA verdicts, and alerts."
    override val backBtn = "Back"
    override val limitsCardTitle = "Guardrails & Operational Limits"
    override val limitsCardSubtitle = "Configure task concurrency, agent steps, meeting rounds, rework & budget caps"
    override val limitConcurrentTasksLabel = "Max Concurrent Tasks"
    override val limitMaxStepsLabel = "Max Steps / Task"
    override val limitMaxMeetingRoundsLabel = "Max Meeting Rounds"
    override val limitProjectBudgetLabel = "Project Budget Cap ($)"
    override val limitEmployeeBudgetLabel = "Per-Employee Cap ($)"
    override val limitReworkMaxLabel = "Max Rework Iterations"
    override val saveLimitsBtn = "Save Limits"
    override val companyPausedLabel = "Company-Wide Pause"
    override val companyPausedSubtitle = "Immediately pauses all schedulers and agent turns while preserving state"
    override val securityPortabilityTitle = "Security, Audit & Portability"
    override val securityPortabilitySubtitle = "Notifications, biometric lock, audit & cost dashboards, and ZIP backup"
    override val notificationsPermLabel = "Execution & Approval Notifications"
    override val grantNotificationsBtn = "Enable Notifications"
    override val biometricLockLabel = "Biometric / Device Lock"
    override val biometricLockSubtitle = "Require Chairman authentication before opening the app"
    override val biometricUnlockTitle = "AI Company Locked by Chairman Security"
    override val biometricUnlockBtn = "Unlock with Biometrics"
    override val openAuditDashboardBtn = "Audit Log & Cost Dashboard"
    override val exportCompanyZipBtn = "Export Company (.zip)"
    override val importCompanyZipBtn = "Import Company (.zip)"
    override val keysExcludedNote = "Security policy: Portable ZIP backups strictly exclude all API keys & vault secrets."
    override val auditAndUsageTitle = "Audit Log & Cost Dashboard"
    override val auditTabLogs = "Audit Log"
    override val usageTabCost = "Usage & Cost"
    override val auditSearchHint = "Search action, actor, or detail..."
    override val auditEmptyHint = "No matching audit events recorded."
    override val usageByProjectTitle = "Spend by Project"
    override val usageByProviderTitle = "Spend by Provider"
    override val usageByEmployeeTitle = "Spend by Specialist"
    override val runDemoProjectBtn = "Run End-to-End Demo Project"
    override val commandPriorityLabel = "Priority"
    override val commandDeadlineHint = "Target deadline (optional, e.g. 2026-12-30)"
    override val commandApprovalsBannerTitle = "Pending Approvals Awaiting Decision"
    override val commandReviewInProjectsBtn = "Review in Projects"
    override val planTabTimeline = "Timeline"
    override val workloadPerfTitle = "Workload & Performance"
    override val workloadActiveTasksLabel = "Active Tasks"
    override val workloadDoneTasksLabel = "Completed"
    override val workloadAvgScoreLabel = "Avg Review Score"
    override val workloadTotalSpendLabel = "Total Spend"
    override val exportFileBtn = "Save / Export"
    override val routingQuickSwitchTitle = "Quick Route & Model Switcher"
    override val routingNoDefaultModel = "No default model set"
    override val routingHealthBtn = "Circuit Health"
    override val undoLabel = "Undo"
    override val routingProfileLabel = "Routing Profile"
    override val routingScopeLabel = "Target Scope"
    override val routingScopeDefault = "Default"
    override val routingScopeUtility = "Utility"
    override val routingScopeDepartment = "Dept"
    override val routingScopeSpecialist = "Specialist"
    override val routingScopeProject = "Project"
    override val routingNoModelsHint = "No cached models yet. Fetch or add models in Settings."
    override val routingBulkApplyAllBtn = "Apply to All Active"
    override val routingBulkApplyDeptBtn = "Apply to Dept"
    override val routingResetOverridesBtn = "Reset Overrides"
    override val routingScreenTitle = "Routing, Circuits & Rate Limits"
    override val routingCircuitsAndRateTitle = "Circuit Breakers & Rate Limits"
    override val routingResetAllCircuitsBtn = "Reset All Circuits"
    override val routingMaxConcurrentLabel = "Max Concurrent"
    override val routingMinIntervalLabel = "Min Interval (ms)"
    override val routingResetCircuitBtn = "Reset Circuit"
    override val routingScopeOverridesTitle = "Active Scope Overrides & Bulk Actions"
    override val routingNoOverridesHint = "No active scope overrides; tasks follow company default and profile."
    override val routingChipDesc = "Quick switch active model route"
    override val limitPerTaskBudgetLabel = "Per-Task Budget Cap ($)"
    override val limitDailySpendCapLabel = "Daily Spend Cap ($)"
    override val budgetCapsEnabledLabel = "Enforce Budget & Spend Caps (OFF = Unrestricted)"
    override val totalTokensLabel = "Total Tokens"
    override val autoApprovePlansSettingLabel = "Auto-approve generated plans"
    override val requireFinalSignOffLabel = "Require final sign-off before delivery"
    override val reviewPassAvgLabel = "Review Pass Avg (5-9.5)"
    override val reviewPassMinLabel = "Review Min Score (3-9)"
    override val tabOperations = "Ops"
    override val operationsTitle = "Hermes Live Operations"
    override val operationsSubtitle = "Real-time turns, tools, skills, memory updates, MCP calls, and Termux approvals"
    override val operationsEmptyTitle = "No live operations recorded yet"
    override val operationsEmptySubtitle = "Agent turns, tool calls, skill activations, memory updates, and approval gates appear here live."
    override val operationsRunningNowLabel = "Running now"
    override val operationsPendingApprovalsTitle = "Pending Approvals (Termux / Device Write / External)"
    override val operationsClearBtn = "Clear Log"
    override val operationsSearchHint = "Search operations, tools, or skills..."
    override val operationsMemorySummaryTitle = "Curated MEMORY & USER Profile"
    override val skillsTitle = "Skills Catalog (SKILL.md)"
    override val skillsSubtitle = "agentskills.io-compatible playbooks injected automatically into employee prompts"
    override val skillsEmptyTitle = "No skills available yet"
    override val skillsEmptySubtitle = "Create a skill, import SKILL.md / ZIP files, or let employees distill playbooks automatically."
    override val skillsAddBtn = "New Skill"
    override val skillsImportBtn = "Import (.md / .zip)"
    override val skillsExportBtn = "Export ZIP"
    override val skillsNameLabel = "Skill Slug (kebab-case)"
    override val skillsDescLabel = "Short Description"
    override val skillsCategoryLabel = "Category (research / finance / engineering / operations)"
    override val skillsBodyLabel = "Playbook Markdown"
    override val automationsTitle = "Scheduled Automations"
    override val automationsSubtitle = "WorkManager jobs surviving device reboot with multi-target delivery"
    override val automationsEmptyTitle = "No automations scheduled"
    override val automationsEmptySubtitle = "Schedule recurring or one-shot jobs delivered to Notifications, Workspace Files, Telegram, or Bridge."
    override val automationsTabJobs = "Schedules"
    override val automationsTabRuns = "Run History"
    override val automationsAddBtn = "New Schedule"
    override val automationsRunNowBtn = "Run Now"
    override val automationsPromptLabel = "Execution Prompt"
    override val automationsIntervalLabel = "Cadence (Hours)"
    override val automationsDeliveryLabel = "Delivery Target"
    override val hermesSettingsTitle = "Hermes Brain & Native Capabilities"
    override val hermesSettingsSubtitle = "Skills, curated memory, SAF phone folders, Cloud MCP servers, Termux & Telegram bridge"
    override val hermesBrainEnabledLabel = "Enable Hermes Brain for all employees"
    override val hermesSkillsEnabledLabel = "Auto-select & inject SKILL.md playbooks"
    override val hermesAutoSkillLabel = "Auto-extract skills after multi-tool tasks"
    override val hermesMemoryNudgeLabel = "Periodic MEMORY & USER reflection nudges"
    override val hermesOpenSkillsBtn = "Skills Catalog"
    override val hermesOpenAutomationsBtn = "Automations"
    override val hermesOpenOperationsBtn = "Live Operations"
    override val hermesFoldersTitle = "Mounted Phone Folders (SAF)"
    override val hermesFoldersSubtitle = "Grant employees safe access to chosen device folders via Android Photo/Document tree picker"
    override val hermesMountFolderBtn = "Mount Phone Folder"
    override val hermesMountReadOnlyLabel = "Mount as Read-Only"
    override val hermesMcpTitle = "Cloud MCP Servers (HTTP / SSE)"
    override val hermesMcpSubtitle = "Connect external MCP servers and sync tools directly into employee toolsets"
    override val hermesAddMcpBtn = "Add MCP Server"
    override val hermesSyncMcpBtn = "Sync Tools"
    override val hermesTermuxTitle = "Termux & Hermes Bridge"
    override val hermesTermuxSubtitle = "Run commands via Termux RUN_COMMAND or HTTP bridge with allowlist & Chairman approval"
    override val hermesTermuxEnableLabel = "Enable termux.exec tool for employees"
    override val hermesTermuxRequireApprovalLabel = "Require Chairman approval before executing commands"
    override val hermesTermuxModeLabel = "Execution Mode"
    override val hermesBridgeUrlLabel = "Hermes HTTP Bridge URL"
    override val hermesAllowlistLabel = "Safe Command Prefix Allowlist"
    override val hermesCopySetupBtn = "Copy Termux Setup Commands"
    override val hermesTestBridgeBtn = "Test Termux / Bridge"
    override val hermesTelegramTitle = "Optional Telegram Gateway (Paired Chats)"
    override val hermesTelegramSubtitle = "Receive commands & deliver reports exclusively to allowlisted paired chat IDs"
    override val hermesTelegramEnableLabel = "Enable Telegram Bridge"
    override val hermesTelegramChatsLabel = "Allowed Paired Chat IDs (comma-separated)"
    override val hermesTelegramTestBtn = "Test Bot"
    override val hermesTelegramPollBtn = "Poll Now"
    override val terminalTitle = "Command Editor & Terminal"
    override val terminalSubtitle = "Run commands on Local Workspace, SAF Phone Folders, Termux & Hermes Bridge"
    override val terminalOpenBtn = "Command Terminal"
    override val terminalRunBtn = "Run"
    override val terminalClearBtn = "Clear"
    override val terminalHint = "Type a command (e.g. ls, ls device, python3 --version)..."
    override val terminalEmptyHint = "Type 'help' for local & SAF phone commands, or switch to Termux / HTTP Bridge to run shell commands."
    override val manageKeysBtn = "Keys"
    override val keyPoolDialogTitle = "Provider Key Pool"
    override val keyLabelInputLabel = "Key Label (e.g. Backup 1)"
    override val addKeyToPoolBtn = "Add Key"
    override val nvidiaKeyPrefixHint = "Note: NVIDIA NIM Cloud keys must start with 'nvapi-'"
    override val fallbackInPriceLabel = "Fallback In ($/1M)"
    override val fallbackOutPriceLabel = "Fallback Out ($/1M)"
    override val probeWithVisionBtn = "Probe + Vision"
    override val estimatedPricingBadge = "Estimated"
}

@Composable
fun rememberAppStrings(language: AppLanguage): AppStrings =
    remember(language) {
        when (language) {
            AppLanguage.AR -> ArabicStrings
            AppLanguage.EN -> EnglishStrings
        }
    }
