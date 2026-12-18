using System.Drawing.Imaging;
using System.Runtime.InteropServices;

namespace Engawa.PcBridge.Capture;

/// <summary>
/// Captures a single top-level window without capturing the desktop or overlapping windows.
/// Client-area PrintWindow(PW_CLIENTONLY | PW_RENDERFULLCONTENT) is tried first so title bars
/// and browser chrome are excluded; if that fails, the full window (DWM-redirected content) or
/// a window-DC BitBlt is used. If a game / DRM surface refuses capture (all-black or fails),
/// the frame is reported as unavailable; no bypass or anti-cheat circumvention is attempted.
/// </summary>
public static class WindowCapture
{
    public static Bitmap? Capture(WindowInfo window, out string? error)
    {
        error = null;
        IntPtr hwnd = window.Handle;
        if (!NativeMethods.IsWindow(hwnd)) { error = "window_gone"; return null; }
        if (NativeMethods.IsIconic(hwnd)) { error = "window_minimized"; return null; }

        // Preferred: client area only (actual content, no window chrome/title).
        if (NativeMethods.GetClientRect(hwnd, out var client) && client.Width >= 16 && client.Height >= 16 &&
            client.Width <= 7680 && client.Height <= 4320)
        {
            var bmp = TryPrint(hwnd, client.Width, client.Height, NativeMethods.PW_CLIENTONLY | NativeMethods.PW_RENDERFULLCONTENT);
            if (bmp != null) return bmp;
            bmp = TryPrint(hwnd, client.Width, client.Height, NativeMethods.PW_CLIENTONLY);
            if (bmp != null) return bmp;
        }

        if (!NativeMethods.GetWindowRect(hwnd, out var rect)) { error = "no_window_rect"; return null; }
        int width = rect.Width, height = rect.Height;
        if (width < 16 || height < 16) { error = "window_too_small"; return null; }
        if (width > 7680 || height > 4320) { error = "window_too_large"; return null; }

        Bitmap? fallback = TryPrint(hwnd, width, height, NativeMethods.PW_RENDERFULLCONTENT);
        if (fallback != null) return fallback;
        fallback = TryPrint(hwnd, width, height, 0);
        if (fallback != null) return fallback;

        // Last resort: BitBlt from the window DC (never from the desktop DC, which could
        // accidentally capture whatever sensitive window happens to overlap the region).
        try
        {
            var bmp = new Bitmap(width, height, PixelFormat.Format32bppArgb);
            bool ok;
            using (var g = Graphics.FromImage(bmp))
            {
                IntPtr hdc = g.GetHdc();
                try
                {
                    IntPtr wdc = NativeMethods.GetWindowDC(hwnd);
                    if (wdc == IntPtr.Zero) { ok = false; }
                    else
                    {
                        try { ok = NativeMethods.BitBlt(hdc, 0, 0, width, height, wdc, 0, 0, NativeMethods.SRCCOPY | NativeMethods.CAPTUREBLT); }
                        finally { NativeMethods.ReleaseDC(hwnd, wdc); }
                    }
                }
                finally { g.ReleaseHdc(hdc); }
            }
            if (ok) return bmp;
            bmp.Dispose();
        }
        catch (Exception ex) when (ex is ExternalException or ArgumentException or OutOfMemoryException)
        {
            error = "capture_exception:" + ex.GetType().Name;
            return null;
        }
        error = "capture_failed";
        return null;
    }

    private static Bitmap? TryPrint(IntPtr hwnd, int width, int height, int flags)
    {
        Bitmap? bmp = null;
        try
        {
            bmp = new Bitmap(width, height, PixelFormat.Format32bppArgb);
            bool ok;
            using (var g = Graphics.FromImage(bmp))
            {
                IntPtr hdc = g.GetHdc();
                try { ok = NativeMethods.PrintWindow(hwnd, hdc, (uint)flags); }
                finally { g.ReleaseHdc(hdc); }
            }
            if (ok) return bmp;
            bmp.Dispose();
            return null;
        }
        catch (Exception ex) when (ex is ExternalException or ArgumentException or OutOfMemoryException)
        {
            bmp?.Dispose();
            return null;
        }
    }
}
