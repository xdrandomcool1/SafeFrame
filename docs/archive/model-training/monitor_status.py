"""
Child Safety Dataset Live Real-Time Dashboard & Telemetry
Features:
- Continuous live refresh (every 1 second)
- Real-time Network Throughput in Megabit/s (Mbps) and MB/s
- Real-time Processing Rate in images/second (kép/mp)
- Dynamic ETA (Hátralévő becsült idő)
- Train / Val split counters and disk space telemetry
"""

import os
import sys
import time
import shutil

try:
    import psutil
except ImportError:
    psutil = None

if hasattr(sys.stdout, "reconfigure"):
    try:
        sys.stdout.reconfigure(encoding="utf-8")
    except Exception:
        pass

DATASET_DIR = r"C:\Users\3arne\Desktop\OTIO\tanitasi anyagok"

def get_stats():
    img_train_path = os.path.join(DATASET_DIR, "images", "train")
    img_val_path = os.path.join(DATASET_DIR, "images", "val")
    lbl_train_path = os.path.join(DATASET_DIR, "labels", "train")
    lbl_val_path = os.path.join(DATASET_DIR, "labels", "val")

    def count_and_size(path):
        if not os.path.exists(path):
            return 0, 0
        c = 0
        s = 0
        try:
            for entry in os.scandir(path):
                if entry.is_file():
                    c += 1
                    s += entry.stat().st_size
        except Exception:
            pass
        return c, s

    train_c, train_s = count_and_size(img_train_path)
    val_c, val_s = count_and_size(img_val_path)
    lbl_train_c, _ = count_and_size(lbl_train_path)
    lbl_val_c, _ = count_and_size(lbl_val_path)

    # Check zip files if present
    zip_s = 0
    try:
        for entry in os.scandir(DATASET_DIR):
            if entry.is_file() and entry.name.endswith(".zip"):
                zip_s += entry.stat().st_size
    except Exception:
        pass

    total_imgs = train_c + val_c
    total_lbls = lbl_train_c + lbl_val_c
    total_bytes = train_s + val_s + zip_s

    return {
        "train_imgs": train_c,
        "val_imgs": val_c,
        "total_imgs": total_imgs,
        "total_lbls": total_lbls,
        "total_bytes": total_bytes,
        "size_mb": total_bytes / (1024 * 1024),
        "size_gb": total_bytes / (1024 * 1024 * 1024),
    }

def format_eta(seconds):
    if seconds <= 0 or seconds > 86400 * 7:
        return "--:--:--"
    m, s = divmod(int(seconds), 60)
    h, m = divmod(m, 60)
    return f"{h:02d}:{m:02d}:{s:02d}"

def run_dashboard(target_goal=1_000_000, once=False):
    # Initial measurements
    prev_time = time.time()
    prev_stats = get_stats()
    prev_net_bytes = psutil.net_io_counters().bytes_recv if psutil else 0

    # Moving average smoothing
    net_mbps_history = []
    fps_history = []

    print("\x1b[?25l", end="") # Hide cursor for flicker-free terminal
    try:
        while True:
            time.sleep(1.0)
            now = time.time()
            dt = max(0.001, now - prev_time)
            cur_stats = get_stats()

            # Network throughput
            cur_net_bytes = psutil.net_io_counters().bytes_recv if psutil else 0
            d_net_bytes = max(0, cur_net_bytes - prev_net_bytes)
            # Megabits per second
            net_mbps = (d_net_bytes * 8.0) / (1_000_000.0 * dt)
            net_mbs = (d_net_bytes / (1024.0 * 1024.0)) / dt

            # Processing throughput
            d_imgs = max(0, cur_stats["total_imgs"] - prev_stats["total_imgs"])
            img_rate = d_imgs / dt

            # Smoothing
            net_mbps_history.append(net_mbps)
            if len(net_mbps_history) > 5:
                net_mbps_history.pop(0)
            avg_mbps = sum(net_mbps_history) / len(net_mbps_history)

            fps_history.append(img_rate)
            if len(fps_history) > 5:
                fps_history.pop(0)
            avg_fps = sum(fps_history) / len(fps_history)

            # ETA calculation
            remaining_imgs = max(0, target_goal - cur_stats["total_imgs"])
            eta_seconds = (remaining_imgs / avg_fps) if avg_fps > 0 else 0

            # Progress bar
            progress_pct = (cur_stats["total_imgs"] / target_goal) * 100.0 if target_goal > 0 else 0.0
            progress_pct = min(100.0, progress_pct)
            bar_len = 32
            filled = int(bar_len * (progress_pct / 100.0))
            bar = "=" * filled + (">" if filled < bar_len else "") + "-" * max(0, bar_len - filled - 1)

            # Free disk space
            _, _, free_b = shutil.disk_usage(DATASET_DIR)
            free_gb = free_b / (1024**3)

            # Clear and render
            out = []
            out.append("==========================================================================")
            out.append("        GYEREKVÉDELMI ADATHALMAZ - ÉLŐ TELEMETRIA ÉS SEBESSÉGMÉRŐ         ")
            out.append("==========================================================================")
            out.append(f" Célkönyvtár: {DATASET_DIR}")
            out.append(f" Haladás:     [{bar}] {progress_pct:6.2f}%")
            out.append("--------------------------------------------------------------------------")
            out.append(f"  ÖSSZES KÉP:             {cur_stats['total_imgs']:>9,} / {target_goal:,} db")
            out.append(f"    - Train (tanító):     {cur_stats['train_imgs']:>9,} db")
            out.append(f"    - Val (validációs):   {cur_stats['val_imgs']:>9,} db")
            out.append(f"  Annotációk (.txt):      {cur_stats['total_lbls']:>9,} db")
            out.append("--------------------------------------------------------------------------")
            out.append(f"  HÁLÓZATI SEBESSÉG:      {avg_mbps:>8.2f} Megabit/s ({net_mbs:>5.1f} MB/s)")
            out.append(f"  FELDOLGOZÁSI SEBESSÉG:  {avg_fps:>8.1f} kép/másodperc")
            out.append(f"  FOGLALT TÁRHELY:        {cur_stats['size_gb']:>8.2f} GB ({cur_stats['size_mb']:>6.1f} MB)")
            out.append(f"  SZABAD HELY (C:):       {free_gb:>8.1f} GB")
            out.append(f"  HÁTRALÉVŐ BECSÜLT IDŐ:  {format_eta(eta_seconds)} (óra:perc:mp)")
            out.append("==========================================================================")
            out.append(" [Leállítás: Ctrl + C billentyűkombinációval]")

            # Refresh screen
            os.system("cls" if os.name == "nt" else "clear")
            print("\n".join(out), flush=True)

            if once or cur_stats["total_imgs"] >= target_goal:
                break

            prev_time = now
            prev_stats = cur_stats
            prev_net_bytes = cur_net_bytes

    except KeyboardInterrupt:
        print("\n\n[*] Monitorozás leállítva. A háttérfolyamat továbbra is aktív.")
    finally:
        print("\x1b[?25h", end="") # Restore cursor

if __name__ == "__main__":
    target = 1_000_000
    is_once = "--once" in sys.argv
    for arg in sys.argv[1:]:
        if arg.isdigit():
            target = int(arg)
    run_dashboard(target_goal=target, once=is_once)
