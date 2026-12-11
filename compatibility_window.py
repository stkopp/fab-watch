"""Windows controls for compatibility reminders."""
import time
import tkinter as tk
from tkinter import ttk

import compatibility as compat
from appearance import BG, FONT, MUTED, PANEL, TEXT


def choose_product(parent, title, current, version, apply):
    window = tk.Toplevel(parent)
    window.title("UE update reminders")
    window.configure(bg=PANEL, padx=18, pady=16)
    window.transient(parent)
    window.resizable(False, False)
    tk.Label(window, text=title, wraplength=420, bg=PANEL, fg=TEXT, font=(FONT, 12, "bold")).pack(anchor="w")
    selection = tk.StringVar(window, current if current in ("all", version) else "")
    choices = [("", "Remind me about updates"), ("all", "Mute all future releases")]
    if version:
        choices.insert(1, (version, f"Mute Unreal Engine {version} only"))
    for value, label in choices:
        tk.Radiobutton(window, text=label, value=value, variable=selection, bg=PANEL, fg=TEXT,
                       activebackground=PANEL, activeforeground=TEXT, selectcolor=BG,
                       font=(FONT, 10)).pack(anchor="w", pady=(7, 0))

    def save():
        apply(selection.get())
        window.destroy()

    ttk.Button(window, text="Save", style="Accent.TButton", command=save).pack(anchor="e", pady=(12, 0))
    return window


class CompatibilityPopup:
    def __init__(self, root):
        self.root = root
        self.window = None
        self.snapshot = None

    def refresh(self, config, databases):
        engine = next((db for db in databases if db.path.parent.name == "engine"), None)
        seller = next((db for db in databases if db.path.parent.parent.name == "profiles"), None)
        version = compat.release(engine) if engine else ""
        rows = compat.missing(seller, version) if seller and config.get(compat.ENABLED, True) else []
        if not rows:
            self.close()
            return
        token = (seller.path, version, tuple((uid, p["title"], tuple(versions)) for uid, p, versions in rows))
        if self.window is not None:
            if self.snapshot == token:
                return
            if self.snapshot[:2] == token[:2]:
                self.close()
                self.show(seller, version, rows, token)
                return
            self.close()
        if compat.due(seller, version, config, time.time()):
            self.show(seller, version, rows, token)
            compat.remember(seller, version, time.time())

    def close(self):
        if self.window is not None:
            self.window.destroy()
            self.window = None
            self.snapshot = None

    def show(self, db, version, rows, token):
        window = self.window = tk.Toplevel(self.root)
        self.snapshot = token
        window.title("Fab Watch | Unreal Engine compatibility")
        window.configure(bg=BG, padx=18, pady=16)
        window.geometry("690x465")
        window.minsize(580, 320)
        window.attributes("-topmost", True)
        window.protocol("WM_DELETE_WINDOW", self.close)
        tk.Label(window, text=f"Unreal Engine {version} compatibility", bg=BG, fg=TEXT,
                 font=(FONT, 17, "bold")).pack(anchor="w")
        tk.Label(window, text="These Fab products do not list support for this release.",
                 bg=BG, fg=MUTED, font=(FONT, 10)).pack(anchor="w", pady=(4, 12))
        footer = tk.Frame(window, bg=BG)
        footer.pack(side="bottom", fill="x", pady=(12, 0))
        ttk.Button(footer, text="Hide this time", style="Accent.TButton", command=self.close).pack(side="right")

        def hide_release():
            with db.db:
                db.set_meta(compat.HIDDEN_RELEASE, version)
            self.close()

        ttk.Button(footer, text="Hide this release for all products",
                   command=hide_release).pack(side="right", padx=(0, 8))
        viewport = tk.Canvas(window, bg=BG, highlightthickness=0)
        bar = ttk.Scrollbar(window, orient="vertical", command=viewport.yview)
        bar.pack(side="right", fill="y")
        viewport.pack(side="left", fill="both", expand=True)
        viewport.configure(yscrollcommand=bar.set)
        contents = tk.Frame(viewport, bg=BG)
        frame_id = viewport.create_window(0, 0, window=contents, anchor="nw")
        contents.bind("<Configure>", lambda _: viewport.configure(scrollregion=viewport.bbox("all")))
        viewport.bind("<Configure>", lambda e: viewport.itemconfigure(frame_id, width=e.width))
        window.bind("<MouseWheel>", lambda e: viewport.yview_scroll(-int(e.delta / 120), "units"))
        for uid, product, versions in rows:
            row = tk.Frame(contents, bg=PANEL, padx=9, pady=7)
            row.pack(fill="x", pady=(0, 5))
            tk.Label(row, text="✕", bg=PANEL, fg="#ff526c", font=(FONT, 20, "bold")).pack(side="left", padx=(0, 8))
            ttk.Button(row, text="Reminder settings…", command=lambda u=uid, p=product: choose_product(
                window, p["title"], compat.product_mute(db, u), version,
                lambda mute: compat.set_product_mute(db, u, mute))).pack(side="right")
            tk.Label(row, text=product["title"], bg=PANEL, fg=TEXT, wraplength=380, justify="left",
                     font=(FONT, 10, "bold")).pack(anchor="w")
            details = "Listed versions  " + compat.version_ranges(versions) if versions else "No shared version for this bundle"
            tk.Label(row, text=details, bg=PANEL, fg=MUTED,
                     wraplength=380, justify="left", font=(FONT, 9)).pack(anchor="w")
        window.lift()
        window.bell()
