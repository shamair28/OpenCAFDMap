"""OpenLauncher's icon on Tk windows (title bar + Windows taskbar)."""
import logging
import os
import subprocess
import sys
import uuid

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
ICO = os.path.join(ROOT, "assets", "openlauncher.ico")
PNG = os.path.join(ROOT, "assets", "openlauncher.png")
LAUNCHER_APP_ID = "OpenCAFDMap.OpenLauncher"


def set_app_id(app_id=LAUNCHER_APP_ID):
    """Call before creating the first window: lets Windows show our icon in the taskbar instead of
    python's (and groups OpenLauncher's windows together)."""
    if sys.platform == "win32":
        try:
            import ctypes
            ctypes.windll.shell32.SetCurrentProcessExplicitAppUserModelID(app_id)
        except Exception:  # noqa: BLE001 - cosmetic only
            pass


def set_launcher_taskbar_identity(win, command):
    if sys.platform != "win32" or not os.path.isfile(ICO):
        return
    import ctypes as ct
    from ctypes import wintypes as wt

    guid = ct.c_ubyte * 16

    class PropertyKey(ct.Structure):
        _fields_ = [("fmtid", guid), ("pid", wt.DWORD)]

    class StringPropVariant(ct.Structure):
        _fields_ = [("vt", wt.USHORT), ("reserved", wt.USHORT * 3),
                    ("text", wt.LPWSTR), ("padding", ct.c_void_p)]

    iid = guid.from_buffer_copy(uuid.UUID("886d8eeb-8cf2-4446-8d02-cdba1dbdcf99").bytes_le)
    app_model = guid.from_buffer_copy(uuid.UUID("9f4c2855-9f79-4b39-a8d0-e1d42de1d5f3").bytes_le)
    properties = (subprocess.list2cmdline(command), f"{ICO},0", "OpenLauncher", LAUNCHER_APP_ID)
    get_store = ct.OleDLL("shell32").SHGetPropertyStoreForWindow
    get_store.argtypes = [wt.HWND, ct.POINTER(guid), ct.POINTER(ct.c_void_p)]
    get_store.restype = ct.HRESULT
    win.withdraw()
    store = ct.c_void_p()
    try:
        win.update_idletasks()
        get_store(int(win.frame(), 0), ct.byref(iid), ct.byref(store))
        vtable = ct.cast(store, ct.POINTER(ct.POINTER(ct.c_void_p)))[0]
        set_value = ct.WINFUNCTYPE(ct.HRESULT, ct.c_void_p,
                                  ct.POINTER(PropertyKey), ct.POINTER(StringPropVariant))(vtable[6])
        for pid, text in enumerate(properties, start=2):
            key = PropertyKey(app_model, pid)
            value = StringPropVariant(31, text=text)
            result = set_value(store, ct.byref(key), ct.byref(value))
            if result < 0:
                raise ct.WinError(result)
    except OSError as exc:
        logging.getLogger(__name__).warning("Could not set the OpenLauncher taskbar identity: %s", exc)
    finally:
        if store:
            ct.WINFUNCTYPE(wt.ULONG, ct.c_void_p)(vtable[2])(store)
        win.deiconify()


def apply(win):
    """Set the icon on a Tk / Toplevel window; silently skips if the files are missing."""
    try:
        if sys.platform == "win32" and os.path.exists(ICO):
            win.iconbitmap(default=ICO)
        elif os.path.exists(PNG):
            import tkinter as tk
            win._ocm_icon = tk.PhotoImage(file=PNG)  # keep a reference
            win.iconphoto(True, win._ocm_icon)
    except Exception:  # noqa: BLE001 - cosmetic only
        pass
