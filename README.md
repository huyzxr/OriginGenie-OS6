<div align="center">

<img src="art/banner.png" alt="OriginGenie OS6 — Hiệu ứng mở/đóng ứng dụng dạng Genie cho OriginOS 6 &amp; 7" width="100%">

# OriginGenie OS6

**Hiệu ứng mở/đóng ứng dụng dạng Genie mượt mà của OriginOS 7 — port hoàn chỉnh lên OriginOS 6**

🌐 **Tiếng Việt** · [English](README.en.md) · [简体中文](README.zh.md) · [Русский](README.ru.md)

[![Phiên bản](https://img.shields.io/github/v/release/huyzxr/OriginGenie-OS6?style=for-the-badge&color=6A45FF&label=Phi%C3%AAn%20b%E1%BA%A3n)](https://github.com/huyzxr/OriginGenie-OS6/releases/latest)
[![Lượt tải](https://img.shields.io/github/downloads/huyzxr/OriginGenie-OS6/total?style=for-the-badge&color=2D6BFF&label=L%C6%B0%E1%BB%A3t%20t%E1%BA%A3i)](https://github.com/huyzxr/OriginGenie-OS6/releases)
[![Giấy phép](https://img.shields.io/github/license/huyzxr/OriginGenie-OS6?style=for-the-badge&color=B43CF0&label=Gi%E1%BA%A5y%20ph%C3%A9p)](LICENSE)
<br>
![OriginOS](https://img.shields.io/badge/OriginOS-6%20%26%207-34C759?style=flat-square&logo=android&logoColor=white)
![LSPosed](https://img.shields.io/badge/LSPosed-System%20Launcher-FF9500?style=flat-square)
![Ngôn ngữ](https://img.shields.io/badge/Ng%C3%B4n%20ng%E1%BB%AF-VI%20%C2%B7%20EN%20%C2%B7%20%E4%B8%AD%20%C2%B7%20RU-30B0C7?style=flat-square)

### [⬇️ Tải APK mới nhất](https://github.com/huyzxr/OriginGenie-OS6/releases/latest) · [🌐 Trang giới thiệu &amp; dùng thử](https://huyzxr.github.io/OriginGenie-OS6/?lang=vi)

</div>

---

**OriginGenie OS6** là bản port và nâng cấp từ module LSPosed **OriginGenie 1.8** (vốn chỉ hỗ trợ OriginOS 7) để hoạt động mượt mà trên **OriginOS 6** của các thiết bị vivo / iQOO, đồng thời bổ sung nút buộc dừng launcher, giao diện 4 ngôn ngữ và thẻ Tác giả / GitHub đồng bộ thời gian thực.

> 📱 Đã kiểm chứng thực tế trên **iQOO Z9 Turbo** (**OriginOS 6** · Android 16 / SDK 36 · `com.bbk.launcher2 16.0.0.811` · LSPosed).

## ✨ Tính năng nổi bật

| | |
| :--- | :--- |
| 🪄 **Tương thích OriginOS 6 &amp; 7** | Cơ chế phân giải 3 tầng (`Os6Contract`): giữ nguyên OriginOS 7, ánh xạ nhanh đã kiểm chứng 51/51 ký hiệu trên OriginOS 6 (`16.0.0.811`), và tự động dò cấu trúc cho các bản OS 6 khác. |
| 🌊 **Hiệu ứng Genie mượt mà** | Biến dạng cửa sổ theo đường cong Bézier khi mở/đóng ứng dụng, hỗ trợ đảo chiều mượt khi vuốt ngắt quãng giữa chừng. |
| 🎛️ **4 preset &amp; thanh trượt chi tiết** | Chọn nhanh **Nhẹ nhàng / Tiêu chuẩn / Nhanh gọn / Nổi bật** hoặc chỉnh riêng tốc độ, độ cong, độ kéo giãn, độ cao bật về và bo góc kèm bản xem trước trực tiếp. |
| 🔄 **Buộc dừng launcher 1 chạm** | Nút buộc dừng `com.bbk.launcher2` tích hợp ngay trong app với cơ chế 2 lớp (Root `su` → Broadcast xác thực danh tính `setShareIdentityEnabled(true)` sang launcher đã hook), sau đó tự quay về màn hình chính. |
| 🌐 **4 ngôn ngữ tích hợp** | **Tiếng Việt · English · 中文 (Giản thể &amp; Phồn thể) · Русский** — đổi trực tiếp trong app không cần đổi ngôn ngữ hệ thống. |
| 👤 **Tác giả &amp; GitHub thời gian thực** | Hiển thị avatar, tiểu sử tác giả, số sao repo và bản phát hành mới nhất từ GitHub API (dùng `ETag`, cache ngoại tuyến, báo huy hiệu `MỚI` khi có bản cập nhật). |

## 🧩 Kiến trúc Port OriginOS 6 (`Os6Contract`)

`com.bbk.launcher2` trên OriginOS 6 thay đổi sơ đồ rối mã (obfuscation) so với OriginOS 7. `Os6Contract.java` tự động phân giải theo 3 tầng an toàn:

1. **Tầng 1 — OriginOS 7 nguyên bản**: kiểm tra chữ ký gốc `u.m.m(Object):int`; nếu khớp sẽ giữ nguyên 100% logic gốc.
2. **Tầng 2 — Ánh xạ nhanh OriginOS 6**: khớp trực tiếp trên bản `16.0.0.811` (`n.n`, `n.k`, `n.j`, `n.p`, `n.l`, `n.a`, `n.d`, `f.j` / `f.a` / `f.k` / `e.c`).
3. **Tầng 3 — Tự động dò cấu trúc**: lần từ các lớp không bị rối mã (`apptransition.sfanim.Transition`, `WindowTransition`, `LauncherAppTransition`, `VivoFloatingIconView`) để hoạt động được trên nhiều bản cập nhật OriginOS 6 khác nhau mà không gây văng launcher.

## 📥 Cài đặt

1. Tải **`OriginGenie-1.8-OS6.apk`** ở [GitHub Releases](https://github.com/huyzxr/OriginGenie-OS6/releases/latest) và cài đặt.
2. Mở **LSPosed → Mô-đun → OriginGenie** → bật module và tích chọn phạm vi **System Launcher** (`com.bbk.launcher2`).
3. Mở ứng dụng **OriginGenie**, chọn hiệu ứng yêu thích rồi bấm **Buộc dừng launcher** ngay trong ứng dụng để áp dụng.

## 🛠️ Build từ mã nguồn

Cần JDK 17+, `apktool`, `aapt2`, và Android SDK (`build-tools 36`, `platforms/android-36` &amp; `android-28`), cùng file APK gốc `OriginGenie-1.8.apk`:

```bash
git clone https://github.com/huyzxr/OriginGenie-OS6.git
cd OriginGenie-OS6
./build.sh /path/to/OriginGenie-1.8.apk
# Sản phẩm: dist/OriginGenie-1.8-OS6.apk
```

## 👤 Tác giả & Ghi công

<table>
  <tr>
    <td><a href="https://github.com/huyzxr"><img src="https://github.com/huyzxr.png?size=160" width="76" alt="huyzxr"></a></td>
    <td><b><a href="https://github.com/huyzxr">@huyzxr</a></b> — <i>Port OriginOS 6 &amp; tính năng mở rộng</i><br>OriginGenie-OS6 · <a href="https://github.com/huyzxr/OriginManager">OriginManager</a> · <a href="https://github.com/huyzxr/vivo-iqoo-thermal-killer">vivo/iQOO Thermal Killer</a> · <a href="https://github.com/huyzxr/SmoothOrigin">SmoothOrigin</a></td>
  </tr>
  <tr>
    <td><a href="https://github.com/proshiv85-byte"><img src="https://github.com/proshiv85-byte.png?size=160" width="76" alt="proshiv85-byte"></a></td>
    <td><b><a href="https://github.com/proshiv85-byte">rDev (@proshiv85-byte)</a></b> — <i>Tác giả gốc (OriginOS 7)</i><br>Kho gốc: <a href="https://github.com/proshiv85-byte/OriginGenie">proshiv85-byte/OriginGenie</a></td>
  </tr>
</table>

Nếu thấy hữu ích, hãy tặng ⭐ cho cả hai kho nhé!

## 📄 Giấy phép

Phần mã nguồn port, tiện ích bổ sung, bản dịch và website phát hành theo giấy phép [MIT](LICENSE). Trân trọng ghi công tác giả gốc **rDev ([@proshiv85-byte](https://github.com/proshiv85-byte))** với dự án **[OriginGenie](https://github.com/proshiv85-byte/OriginGenie)** cho OriginOS 7.
