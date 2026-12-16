"""OpenLauncher interface localization (English / 简体中文).

Design goals
- No third-party dependency: plain Python, read by the tkinter launcher and by ocm helpers.
- English stays the fallback: any key missing from ZH is shown as-is, so upstream strings that
  have not been translated yet never break the UI.
- Language is chosen by config.json's "ui_language": "en", "zh" or "" (follow the system locale).

Usage:
    import i18n
    i18n.set_language(cfg.get("ui_language", ""))   # call once at startup
    i18n.tr("Start E-Sys")                         # -> "启动 E-Sys" in Chinese mode
"""
import json
import locale
import os

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CONFIG_FILE = os.path.join(ROOT, "config.json")

# Display label (already translated) -> stored code. Kept here so the Settings combobox and
# config.json agree on the same values, whichever language is currently active.
LANGUAGES = (("", "Follow system"), ("en", "English"), ("zh", "中文 (Chinese)"))


def language_label(code):
    """Stored code -> label shown in the language combobox (translated when in Chinese mode)."""
    code = (code or "").strip()
    for c, label in LANGUAGES:
        if c == code:
            return tr(label)
    return tr("Follow system")


def language_code(label):
    """Combobox label (English or Chinese) -> stored code. Unknown input -> '' (follow system)."""
    text = (label or "").strip()
    for c, lbl in LANGUAGES:
        if text in (lbl, tr(lbl), c):
            return c
    return ""


def detect_system_language():
    """Best-effort system UI language. Returns 'zh' for Chinese locales, else 'en'."""
    candidates = []
    try:
        candidates.append(locale.getlocale()[0] or "")
    except Exception:  # noqa: BLE001 - locale data can be incomplete
        pass
    for var in ("LC_ALL", "LC_MESSAGES", "LANG"):
        candidates.append(os.environ.get(var, ""))
    if os.name == "nt":
        try:
            import ctypes
            lang_id = ctypes.windll.kernel32.GetUserDefaultUILanguage() & 0xFFFF
            candidates.append({0x0804: "zh_CN", 0x0404: "zh_TW", 0x0C04: "zh_HK"}.get(lang_id, ""))
        except Exception:  # noqa: BLE001 - cosmetic, never block startup
            pass
    for value in candidates:
        v = (value or "").lower().replace("-", "_")
        if v.startswith("zh") or "_zh" in v:
            return "zh"
    return "en"


def _configured_language():
    """Read ui_language straight from config.json (no import of config.py: avoids a cycle)."""
    try:
        with open(CONFIG_FILE, encoding="utf-8") as f:
            code = (json.load(f).get("ui_language") or "").strip().lower()
    except (OSError, ValueError):
        code = ""
    return code if code in ("en", "zh") else ""


_language = None


def set_language(code):
    """Set the active language. '' = follow the system locale."""
    global _language
    code = (code or "").strip().lower()
    _language = code if code in ("en", "zh") else detect_system_language()


def language():
    """Currently active language code ('en' or 'zh'), resolving '' on first use."""
    global _language
    if _language is None:
        _language = _configured_language() or detect_system_language()
    return _language


def tr(text):
    """Translate a user-facing English string into the active language.

    Unknown strings are returned unchanged, so new upstream text is always readable.
    """
    if language() != "zh":
        return text
    return ZH.get(text, text)


# Chinese translations. Keys are the exact English source strings used in openlauncher.py,
# esys.py and config.py. The launcher's own brand names and technical identifiers stay as-is.
ZH = {
    # ---- settings fields -------------------------------------------------------
    "E-Sys folder": "E-Sys 文件夹",
    "contains E-Sys.bat, jre\\ and lib\\": "包含 E-Sys.bat、jre\\ 和 lib\\",
    "empty = the one E-Sys is set up with": "留空 = 使用 E-Sys 中配置的路径",
    "psdzdata folder": "psdzdata 文件夹",
    "Main series": "主车系",
    "Your car's main series (F030 for an F82). Value labels and their option codes are worked out for it; names "
    "don't depend on it. Not the E-Sys target: see the lookup below":
        "您车辆的主车系（例如 F82 对应 F030）。值标签及其选装代码据此计算；名称不受影响。"
        "这不是 E-Sys 的连接目标，请参阅下方的查询工具。",
    "Reference vehicle": "参考车型",
    "shortens value labels to what matters for this vehicle class": "将值标签简化为此车型类别相关的内容",
    "E-Sys UI scale": "E-Sys 界面缩放",
    "try 1 if E-Sys's window gets drawn over itself on a scaled display":
        "在缩放显示器上若 E-Sys 窗口出现重叠，可尝试设为 1",
    "E-Sys language": "E-Sys 语言",
    "E-Sys's menus and messages, for E-Sys started by OpenLauncher":
        "E-Sys 的菜单和提示语言，仅对由 OpenLauncher 启动的 E-Sys 生效",
    "Workspace": "工作区",
    "DB, decrypted cache, definitions, logs (never committed)": "数据库、解密缓存、定义、日志（永不提交）",
    "BimmerCode backups": "BimmerCode 备份",
    "optional: folder with your .cod (iOS) or .dat (Android) backups":
        "可选：存放 .cod（iOS）或 .dat（Android）备份的文件夹",
    "Cheat sheets": "作弊码表",
    "optional: FDL cheat-sheet XMLs (imported locally only)": "可选：FDL 作弊码表 XML（仅在本地导入）",
    "optional: decrypted DiagDocDb .sqlite (option-code titles)":
        "可选：已解密的 DiagDocDb .sqlite（用于显示选装代码标题）",
    "Interface language": "界面语言",
    "OpenLauncher's own language; changing it restarts the app": "OpenLauncher 的界面语言；更改后自动重启生效",
    "Follow system": "跟随系统",
    "中文 (Chinese)": "中文 (Chinese)",

    # ---- window title ----------------------------------------------------------
    "OpenLauncher {v} - Open CAFD Map": "OpenLauncher {v} - 开源 CAFD 映射",

    # ---- navigation / pages ----------------------------------------------------
    "⌂   Home": "⌂   主页",
    "Home": "主页",
    "Start E-Sys, build definitions, stay up to date": "启动 E-Sys、构建定义、保持最新",
    "⚙   Settings": "⚙   设置",
    "Settings": "设置",
    "Paths and options, saved to config.json": "路径与选项，保存至 config.json",
    "≡   Activity": "≡   活动日志",
    "Activity": "活动日志",
    "Everything OpenLauncher did this session": "本次会话中 OpenLauncher 执行的所有操作",
    "Part of the Open CAFD Map project": "Open CAFD Map 项目的一部分",
    "source checkout": "源码版本",
    "Top up my gas tank on Ko-fi?": "在 Ko-fi 上请我喝杯咖啡？",
    "OpenLauncher is free. If you paid for it, ask for a refund and download the verified release from GitHub.":
        "OpenLauncher 完全免费。如果您付费购买了它，请申请退款并从 GitHub 下载经过校验的正式版本。",

    # ---- home ------------------------------------------------------------------
    "Launch": "启动",
    "Launch E-Sys or BimmerCode Backup Editor": "启动 E-Sys 或 BimmerCode 备份编辑器",
    "▶  Start E-Sys": "▶  启动 E-Sys",
    "▶  Start E-Sys (clean boot)": "▶  启动 E-Sys（纯净启动）",
    "BimmerCode Backup Editor": "BimmerCode 备份编辑器",
    "E-SYS": "E-SYS",
    "PSDZDATA": "PSDZDATA",
    "E-SYS LABELS": "E-SYS 标签",
    "BACKUP EDITOR": "备份编辑器",
    "Definitions": "定义",
    "Build definitions": "构建定义",
    "Not needed: E-Sys and the BC Backup Editor build on demand":
        "无需手动构建：E-Sys 和备份编辑器会按需生成",
    "Apply names": "应用名称",
    "After editing names": "编辑名称文件后使用",
    "Check contributions": "检查贡献内容",
    "Before you contribute": "提交贡献前使用",
    "Updates": "更新",
    "DEFINITIONS (NAMES)": "定义（名称）",
    "LAUNCHER": "启动器",
    "Check for updates": "检查更新",
    "Check for launcher update": "检查启动器更新",
    "Force update": "强制更新",
    "Back to stable": "返回稳定版",
    "You're on the v3 preview": "当前使用 v3 预览版",
    "Try the preview": "体验预览版",
    "Test the next v3 version early; Back to stable returns any time":
        "提前体验下一个 v3 版本；可随时返回稳定版",
    "Names": "名称",
    "Logs": "日志",
    "Desktop shortcut": "桌面快捷方式",
    "Ready.": "就绪。",

    # ---- launch options --------------------------------------------------------
    "⚙  Launch options  ▾": "⚙  启动选项  ▾",
    "Name Injection": "名称注入",
    "Names and value labels in the CAF / FDL trees and the vehicle profile":
        "在 CAF / FDL 树和车辆配置文件中显示名称与值标签",
    "Build labels on demand": "按需构建标签",
    "New CAFD versions are labelled in the background": "在后台为新的 CAFD 版本生成标签",
    "Additional Utilities": "附加工具",
    "Compare NCD, Cheat Sheet, FA Helper and DTC in E-Sys's navigation bar":
        "在 E-Sys 导航栏中加入 NCD 对比、作弊码表、FA 助手和 DTC",
    "FA / SVT auto-backup": "FA / SVT 自动备份",
    "Copies every FA / SVT read from the car to FA\\FABak and SVT\\SVTBak":
        "将从车辆读取的每份 FA / SVT 复制到 FA\\FABak 和 SVT\\SVTBak",
    "Clean boot (troubleshooting)    –  start your E-Sys.bat as it is, no OpenLauncher features":
        "纯净启动（故障排查）    –  原样运行 E-Sys.bat，不加载任何 OpenLauncher 功能",
    "Turn all features on": "开启所有功能",
    "Clean boot: E-Sys.bat as it is, no OpenLauncher features":
        "纯净启动：原样运行 E-Sys.bat，无 OpenLauncher 功能",
    "Off: ": "已关闭：",
    "All features on": "所有功能已开启",

    # ---- settings page ---------------------------------------------------------
    "Paths": "路径",
    "Browse": "浏览…",
    "Chassis lookup: main series and E-Sys connection target": "底盘查询：主车系与 E-Sys 连接目标",
    "BMW gives every chassis two codes that often look alike. The main series (setting above) is what "
    "OpenLauncher works out value labels for. The E-Sys connection target is what you select when "
    "connecting in E-Sys, the start of the car's I-step.":
        "宝马为每个底盘分配了两个容易混淆的代码。上面的“主车系”用于 OpenLauncher 计算值标签；"
        "“E-Sys 连接目标”是在 E-Sys 中连接时选择的代码，即车辆 I-step 的开头部分。",
    "Choose your chassis code": "选择您的底盘代码",
    "No chassis list yet: Check for updates brings data\\fa": "暂无底盘列表：点击“检查更新”获取 data\\fa",
    "Options": "选项",
    "Export every CAFD version (bigger; otherwise the newest 3 plus the versions in your BimmerCode backups)":
        "导出所有 CAFD 版本（占用更大空间；否则仅导出最新 3 个版本及 BimmerCode 备份中出现的版本）",
    "Try anyway: allow Cheat Sheet Apply on E-Sys versions OpenLauncher wasn't tested with (tested: 25.x)":
        "仍然尝试：允许在未经测试的 E-Sys 版本上使用“作弊码表应用”（已测试：25.x）",
    "Save settings": "保存设置",
    "Open logs folder": "打开日志文件夹",
    "Clear": "清空",
    "SQLite": "SQLite 数据库",
    "All": "所有文件",

    # ---- status ----------------------------------------------------------------
    "Found": "已找到",
    "Not found": "未找到",
    "Set the E-Sys folder in Settings": "请在“设置”中指定 E-Sys 文件夹",
    "Ready": "就绪",
    "Check the psdzdata folder": "请检查 psdzdata 文件夹",
    " CAFDs": " 个 CAFD",
    "Others built on demand": "其余按需生成",
    "Built as you open CAFDs": "打开 CAFD 时生成",
    "On demand": "按需",
    " CAFD versions from your backups": " 个来自备份的 CAFD 版本",
    "Definitions built": "定义已构建",
    "Built when you open it": "打开时构建",
    " or BimmerCode Backup Editor": " 或 BimmerCode 备份编辑器",
    "Launch E-Sys ": "启动 E-Sys ",
    "(unknown version)": "（版本未知）",

    # ---- update states ---------------------------------------------------------
    "Installed ": "已安装 ",
    "Available ": "可用 ",
    "Update now": "立即更新",
    "Definitions up to date": "定义已是最新",
    "Working...": "处理中…",
    ", available ": "，可用 ",
    " - update available": " - 有可用更新",
    "Definitions: installed ": "定义：已安装 ",
    "Update check: ": "更新检查：",
    "Update launcher": "更新启动器",
    "Launcher up to date": "启动器已是最新",
    "Launcher updates off": "启动器更新已关闭",
    "Installed launcher: git clone": "已安装启动器：git 克隆",
    "Installed launcher: ": "已安装启动器：",
    "     Available: v": "     可用：v",
    "Launcher (git clone): ": "启动器（git 克隆）：",
    " new commit(s) (Updates > Update launcher)": " 个新提交（更新 > 更新启动器）",
    "Launcher: installed v": "启动器：已安装 v",
    ", newest v": "，最新 v",
    " - update available (Updates > Update launcher)": " - 有可用更新（更新 > 更新启动器）",
    "Launcher update check: ": "启动器更新检查：",
    "Your definitions were made by another OpenLauncher or definitions version: applying the installed "
    "names to them (Start E-Sys is available again when this is done)":
        "当前定义由另一个 OpenLauncher 或定义版本生成：正在为其应用已安装的名称（完成后即可再次启动 E-Sys）",

    # ---- dialogs ---------------------------------------------------------------
    "Update definitions": "更新定义",
    "You changed or added ": "您修改或添加了 ",
    "\n\nYou changed or added ": "\n\n您修改或添加了 ",
    " file(s) in names/definitions/data (e.g. ": " 个 names/definitions/data 中的文件（例如 ",
    ").\nThey will be backed up to workspace\\backups and replaced by the published versions. Continue?":
        "）。这些文件会先备份到 workspace\\backups，然后替换为发布版本。是否继续？",
    ").\nThey will be backed up to workspace\\backups and replaced by the published versions. ":
        "）。这些文件会先备份到 workspace\\backups，然后替换为发布版本。",
    "); setup replaces those folders, so they are backed up to workspace\\backups first.":
        "）；设置会替换这些文件夹，因此会先备份到 workspace\\backups。",
    "Wait for the current task to finish first.": "请先等待当前任务完成。",
    "Close E-Sys first: it runs Open CAFD Map's files from this install, and the update replaces them.":
        "请先关闭 E-Sys：它正在使用当前安装目录中的 Open CAFD Map 文件，而更新会替换这些文件。",
    "This moves the git clone in": "这会将以下目录中的 git 克隆",
    "even if you changed files or made commits. Nothing is lost:\n\n"
    "  - uncommitted changes are saved to a git stash (git stash list)\n"
    "  - local commits are saved to a branch named openlauncher-backup-<time>\n\n"
    "Your workspace and config.json are not touched. Force update now?":
        "即使您修改过文件或有过本地提交也不会丢失内容：\n\n"
    "  - 未提交的更改会保存到 git stash（可用 git stash list 查看）\n"
    "  - 本地提交会保存到名为 openlauncher-backup-<时间> 的分支\n\n"
    "您的工作区和 config.json 不会受影响。现在强制更新吗？",
    ", even if you changed files or made commits. Nothing is lost:\n\n"
    "  - uncommitted changes are saved to a git stash (git stash list)\n"
    "  - local commits are saved to a branch named openlauncher-backup-<time>\n\n"
    "Your workspace and config.json are not touched. Force update now?":
        "移动到 origin 目标，即使您修改过文件或有过本地提交也不会丢失内容：\n\n"
    "  - 未提交的更改会保存到 git stash（可用 git stash list 查看）\n"
    "  - 本地提交会保存到名为 openlauncher-backup-<时间> 的分支\n\n"
    "您的工作区和 config.json 不会受影响。现在强制更新吗？",
    "the latest release": "最新版本",
    "Update now?": "现在更新吗？",
    "OpenLauncher closes and ": "OpenLauncher 将关闭，并将 ",
    " is installed into": " 安装到",
    "Your workspace and settings are kept. OpenLauncher starts again when it's done.":
        "您的工作区和设置会保留，完成后 OpenLauncher 会自动重新启动。",
    "This switches the git clone in": "这会将以下目录中的 git 克隆切换到",
    " branch (v3 preview) and restarts OpenLauncher. Uncommitted changes are saved to a git stash and local "
    "commits to a backup branch first. Your workspace and config.json are not touched.":
        " 分支（v3 预览版）并重启 OpenLauncher。未提交的更改会保存到 git stash，本地提交会先保存到备份分支。"
        "您的工作区和 config.json 不会受影响。",
    "\n\nTo come back: Updates > Back to stable (installs the newest stable release).":
        "\n\n如何返回：更新 > 返回稳定版（会安装最新的稳定版本）。",
    "There's no preview newer than this version right now. Check again later.":
        "目前没有比当前版本更新的预览版，请稍后再试。",
    "Install the preview now?": "现在安装预览版吗？",
    " branch (stable launcher) and restarts OpenLauncher. Uncommitted changes are saved to a git stash and local "
    "commits to a backup branch first. Your workspace and config.json are not touched.":
        " 分支（稳定版启动器）并重启 OpenLauncher。未提交的更改会保存到 git stash，本地提交会先保存到备份分支。"
        "您的工作区和 config.json 不会受影响。",
    "No stable release was found. Check again later.": "未找到稳定版本，请稍后再试。",
    "Go back to stable now?": "现在返回稳定版吗？",
    "\n\nSwitch now?": "\n\n现在切换吗？",
    "Settings saved to config.json": "设置已保存到 config.json",
    "ISTA DiagDocDb": "ISTA DiagDocDb",
    "This file can't be used as the ISTA DiagDocDb:": "此文件无法用作 ISTA DiagDocDb：",
    "It's optional: Build definitions uses the option titles that ship with Open CAFD Map instead. "
    "Clear the field if you don't have a decrypted copy.":
        "此项为可选项：构建定义时会改用 Open CAFD Map 内置的选装代码标题。如果没有解密副本，请清空此字段。",

    # ---- build / start dialogs -------------------------------------------------
    "You don't need a full build anymore.": "现在不再需要完整构建了。",
    "• E-Sys: OpenLauncher names each CAFD the first time you open it.":
        "• E-Sys：OpenLauncher 会在您首次打开每个 CAFD 时为其生成名称。",
    "The Backup Editor doesn't need a full build anymore.": "备份编辑器也不再需要完整构建。",
    "• E-Sys: Build labels on demand is off in Launch options, so E-Sys only shows names for CAFDs a full "
    "build has built. Turn it on and you don't need this.":
        "• E-Sys：“启动选项”中的“按需构建标签”已关闭，因此 E-Sys 只会对完整构建过的 CAFD 显示名称。"
        "开启該选项后便无需完整构建。",
    "• BimmerCode Backup Editor: when you open it or import backups, it builds definitions for only "
    "the CAFDs in your backups, usually in under a minute.":
        "• BimmerCode 备份编辑器：打开或导入备份时，它只会为备份中涉及的 CAFD 构建定义，通常不到一分钟。",
    "A full build reads every CAFD in your psdzdata for one main series and can take half an hour or "
    "more. It's only needed for the command-line search tools.":
        "完整构建会针对一个主车系读取 psdzdata 中的每一个 CAFD，可能耗时半小时以上。"
        "只有命令行搜索工具才需要它。",
    "• BimmerCode Backup Editor: when you open it or import backups, it builds definitions for only "
    "the CAFDs in your backups, usually in under a minute.\n\n"
    "A full build reads every CAFD in your psdzdata for one main series and can take half an hour or "
    "more. It's only needed for the command-line search tools.\n\n":
        "• BimmerCode 备份编辑器：打开或导入备份时，它只会为备份中涉及的 CAFD 构建定义，通常不到一分钟。\n\n"
        "完整构建会针对一个主车系读取 psdzdata 中的每一个 CAFD，可能耗时半小时以上。"
        "只有命令行搜索工具才需要它。\n\n",
    "Option titles: ": "选装代码标题：",
    "\n\nRun a full build anyway?": "\n\n仍要执行完整构建吗？",
    ".\n\nRun a full build anyway?": "。\n\n仍要执行完整构建吗？",
    "Set the E-Sys folder first (it is used to decrypt your psdzdata).":
        "请先设置 E-Sys 文件夹（它用于解密您的 psdzdata）。",
    "E-Sys is already running": "E-Sys 已在运行",
    "An E-Sys window is already open. Two E-Sys instances can conflict (PsdZ). Start another one anyway?":
        "已有一个 E-Sys 窗口打开。两个 E-Sys 实例可能产生冲突（PsdZ）。仍要再启动一个吗？",
    "could not create the shortcut": "无法创建快捷方式",

    # ---- config.py status text -------------------------------------------------
    "Optional: not set, the shipped option titles are used": "可选：未设置，将使用内置的选装代码标题",
    "✓ Decrypted DiagDocDb: option titles come from ISTA": "✓ 已解密的 DiagDocDb：选装代码标题来自 ISTA",
    "Encrypted (ISTA's own file) or not a database": "已加密（ISTA 自有文件）或不是数据库",
    "File not found": "未找到文件",
    "Not ISTA's DiagDocDb": "不是 ISTA 的 DiagDocDb",
    "Can't be read": "无法读取",
    "Builds use the shipped option titles instead.": "构建时将改用内置的选装代码标题。",
    "✗ File not found: the shipped option titles are used": "✗ 未找到文件：将使用内置的选装代码标题",
    "✗ Encrypted (ISTA's own file) or not a database: the shipped option titles are used":
        "✗ 已加密（ISTA 自有文件）或不是数据库：将使用内置的选装代码标题",
    "✗ Not ISTA's DiagDocDb: the shipped option titles are used": "✗ 不是 ISTA 的 DiagDocDb：将使用内置的选装代码标题",
    "✗ Can't be read: the shipped option titles are used": "✗ 无法读取：将使用内置的选装代码标题",
    "file not found": "未找到文件",
    "not a plain SQLite database: ISTA's own DiagDocDb is encrypted, and only a decrypted copy works":
        "不是纯 SQLite 数据库：ISTA 自带的 DiagDocDb 已加密，只有解密后的副本可用",
    "doesn't have ISTA's option table (XEP_SALAPAS): not a DiagDocDb":
        "缺少 ISTA 的选装代码表（XEP_SALAPAS）：不是 DiagDocDb",

    # ---- E-Sys language / UI scale choices ------------------------------------
    "E-Sys default (its own UI.Scale)": "E-Sys 默认（使用其 UI.Scale）",
    "1 - no scaling": "1 - 不缩放",
    "E-Sys default (its own language setting)": "E-Sys 默认（使用其语言设置）",
    "English": "英语",
    "German (Deutsch)": "德语 (Deutsch)",

    # ---- messagebox titles / log lines ----------------------------------------
    "Start E-Sys": "启动 E-Sys",
    "Start E-Sys (clean boot)": "启动 E-Sys（纯净启动）",
    "E-Sys started with a clean boot: ": "E-Sys 已通过纯净启动：",
    " as it is ": " 原样运行 ",
    "without OpenLauncher's features. Turn Clean boot off in Launch options for labels and tools.":
        "不加载任何 OpenLauncher 功能。请在“启动选项”中关闭“纯净启动”以启用标签和工具。",
}


if __name__ == "__main__":
    # Small self-check: 'python ocm/i18n.py' lists untranslated keys that appear in the source tree.
    import re
    import sys
    source = ""
    for name in ("openlauncher.py", os.path.join("ocm", "esys.py"), os.path.join("ocm", "config.py")):
        path = os.path.join(ROOT, name)
        if os.path.exists(path):
            source += open(path, encoding="utf-8").read()
    keys = set(re.findall(r'\b(?:tr|L)\(\s*"((?:[^"\\]|\\.)*)"', source))
    missing = sorted(k for k in keys if k not in ZH and len(k) > 2)
    print(f"translated keys: {len(ZH)}; referenced: {len(keys)}; untranslated: {len(missing)}")
    for k in missing:
        print("  MISSING:", k)
    sys.exit(0)
