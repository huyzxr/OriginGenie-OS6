<div align="center">

<img src="art/banner.png" alt="OriginGenie OS6 — Hiệu ứng mở/đóng ứng dụng dạng Genie cho OriginOS 6 &amp; 7" width="100%">

# OriginGenie OS6

**Hiệu ứng mở/đóng ứng dụng dạng Genie mượt mà — tự động nhận diện cả ROM Nội địa (OriginOS 5/6/7 · `com.bbk.launcher2`) &amp; ROM Quốc tế (OriginOS 6 Global · `com.android.launcher3`)**

🌐 **Tiếng Việt** · [English](README.en.md) · [简体中文](README.zh.md) · [Русский](README.ru.md)

[![Phiên bản](https://img.shields.io/github/v/release/huyzxr/OriginGenie-OS6?style=for-the-badge&color=6A45FF&label=Phi%C3%AAn%20b%E1%BA%A3n)](https://github.com/huyzxr/OriginGenie-OS6/releases/latest)
[![Lượt tải](https://img.shields.io/github/downloads/huyzxr/OriginGenie-OS6/total?style=for-the-badge&color=2D6BFF&label=L%C6%B0%E1%BB%A3t%20t%E1%BA%A3i)](https://github.com/huyzxr/OriginGenie-OS6/releases)
[![Giấy phép](https://img.shields.io/github/license/huyzxr/OriginGenie-OS6?style=for-the-badge&color=B43CF0&label=Gi%E1%BA%A5y%20ph%C3%A9p)](LICENSE)
<br>
![ROM](https://img.shields.io/badge/ROM-CN%20OriginOS%205%C2%B76%C2%B77%20%7C%20Global%20OS%206-34C759?style=flat-square&logo=android&logoColor=white)
![LSPosed](https://img.shields.io/badge/LSPosed-System%20Launcher-FF9500?style=flat-square)
![Ngôn ngữ](https://img.shields.io/badge/Ng%C3%B4n%20ng%E1%BB%AF-VI%20%C2%B7%20EN%20%C2%B7%20%E4%B8%AD%20%C2%B7%20RU-30B0C7?style=flat-square)

### [⬇️ Tải APK mới nhất](https://github.com/huyzxr/OriginGenie-OS6/releases/latest) · [🌐 Trang giới thiệu &amp; dùng thử](https://huyzxr.github.io/OriginGenie-OS6/?lang=vi)

</div>

---

**OriginGenie OS6** là bản port đa thế hệ &amp; đa vùng ROM từ module LSPosed **OriginGenie 1.8** (tác giả gốc `@proshiv85-byte`, vốn dành cho OriginOS 7) để hoạt động tự động và mượt mà trên cả **ROM Nội địa Trung Quốc (OriginOS 5, 6, 7 — `com.bbk.launcher2`)** lẫn **ROM Quốc tế (OriginOS 6 Global — `com.android.launcher3`)** của thiết bị vivo / iQOO — chỉ với **1 file APK duy nhất**, tích hợp nút buộc dừng launcher, 4 ngôn ngữ, tải SmoothOrigin và cập nhật trực tiếp trong app.

> 📱 Đã kiểm chứng trên bytecode thật cả 3 nền tảng: **OriginOS 6 Nội địa** (`com.bbk.launcher2 16.0.0.811` · Android 16), **OriginOS 6 Quốc tế** (`com.android.launcher3 16.0.0.830` · Android 16 · `overseas=1`), và **OriginOS 5** (`com.bbk.launcher2 15.0.1.690` · Android 15) · LSPosed.

## ✨ Tính năng nổi bật

| | |
| :--- | :--- |
| 🌏 **Tự động hook ROM Nội địa &amp; Quốc tế** | Một APK duy nhất tự nhận diện đúng tên gói &amp; engine launcher: máy Nội địa (`com.bbk.launcher2` · OriginOS 5/6/7) tự hook nhánh Nội địa, máy Quốc tế (`com.android.launcher3` · OriginOS 6 Global `16.0.0.830`) tự hook nhánh Quốc tế (`gdt.gdm` / `gdh.gdj` + tự dò từ điển R8 `gda..gdz`), đồng thời tự cập nhật phạm vi LSPosed, `HomeStore` và nút Buộc dừng launcher cho cả 2 gói. |
| 🌊 **Hiệu ứng Genie mượt mà** | Biến dạng cửa sổ theo đường cong Bézier khi mở/đóng ứng dụng, hỗ trợ đảo chiều mượt khi vuốt ngắt quãng giữa chừng. |
| 🧬 **Hai chế độ: Chưa tối ưu &amp; Đã tối ưu** | **Chưa tối ưu** là hiệu ứng gốc OriginGenie 1.8, giữ nguyên và được tự động so với bản gốc ở mỗi bản phát hành (`test/verify_engine_unchanged.py`). **Đã tối ưu** (mặc định) chạy trên bản sao riêng (`Smooth*`) với **renderer EGL/GLES 3.0 riêng (`GenieGl`)** tách hoàn toàn khỏi `RenderThread` của launcher (độ phân giải gốc 1.0×, tự kiểm tra &amp; fallback an toàn), tối ưu riêng cho **60 Hz** (`preferredFrameTimeline`, ADPF `≤ 10 ms`, cold-start `33 ms`) lẫn **144 Hz**, và giữ biểu tượng đi mượt cùng trang khi vuốt ngang lúc đóng app (`SidewaysShift`). Đổi ngay trong app, không cần khởi động lại launcher. |
| ✨ **Gợi ý &amp; Công tắc SplashScreen đồng bộ 2 chiều** | Tích hợp lưu ý khuyên tắt **SplashScreen** để hiệu ứng mở ứng dụng Genie liền mạch và đẹp hơn, kèm công tắc bật/tắt ngay trong app đồng bộ trực tiếp 2 chiều với khóa `splash_screen_use_legacy_v2` trong **Cài đặt nhà phát triển** (hỗ trợ cả không cần Root qua launcher đã hook lẫn Root `su`) và nút mở nhanh Cài đặt nhà phát triển. |
| 🎛️ **4 preset &amp; thanh trượt chi tiết** | Chọn nhanh **Nhẹ nhàng / Tiêu chuẩn / Nhanh gọn / Nổi bật** hoặc chỉnh riêng tốc độ, độ cong, độ kéo giãn, độ cao bật về và bo góc kèm bản xem trước trực tiếp. |
| 🔄 **Buộc dừng launcher 1 chạm** | Nút buộc dừng `com.bbk.launcher2` tích hợp ngay trong app với cơ chế 2 lớp (Root `su` → Broadcast xác thực danh tính `setShareIdentityEnabled(true)` sang launcher đã hook), sau đó tự quay về màn hình chính. |
| 🌐 **4 ngôn ngữ tích hợp** | **Tiếng Việt · English · 中文 (Giản thể &amp; Phồn thể) · Русский** — đổi trực tiếp trong app không cần đổi ngôn ngữ hệ thống. |
| 👤 **Tác giả, GitHub &amp; Cập nhật trong app** | Đồng bộ thời gian thực avatar, số sao và bản phát hành mới nhất từ GitHub API (`ETag` + cache ngoại tuyến), hiện huy hiệu `MỚI`, **tải và cài APK cập nhật trực tiếp ngay trong ứng dụng**; kèm **GitHub Actions** tự build &amp; phát hành mỗi khi push tag `v*`. |

## 🧩 Kiến trúc Tự động Hook Đa ROM (`Os6Contract` + `Os5Contract`)

ROM Nội địa dùng gói `com.bbk.launcher2`, trong khi **OriginOS 6 Quốc tế** dùng gói **`com.android.launcher3`** với từ điển rối mã R8 riêng (`gda..gdz`). Module tự động phân giải an toàn theo 4 nhánh không cần bật tay:

1. **OriginOS 7 Nội địa (nguyên bản)**: kiểm tra đầy đủ chữ ký `WindowVTransition`, `u.j` và `u.m.m(Object):int`; nếu khớp giữ nguyên 100% logic gốc.
2. **OriginOS 6 Nội địa (`com.bbk.launcher2`)**: ánh xạ nhanh 51/51 ký hiệu đã kiểm chứng trên `16.0.0.811` (`n.n`, `n.k`, `n.j`, `n.p`, `n.l`, `n.a`, `n.d`, `f.j`).
3. **OriginOS 6 Quốc tế (`com.android.launcher3`)**: ánh xạ nhanh 51/51 ký hiệu đã kiểm chứng trên `16.0.0.830` (`gdt.gdm`, `gdt.gdj`, `gdt.gdi`, `gdt.gdo`, `gdt.gdk`, `gdt.gda`, `gdt.gdd`, `gdh.gdj`) + bộ tự dò cấu trúc phổ quát qua `apptransition.sfanim.*` tự nhận diện tiền tố R8 (`gd*`) cho các build Quốc tế/Nội địa `16.x` khác.
4. **OriginOS 5 (`com.bbk.launcher2` · `Os5Contract.java`)**: bộ chuyển đổi riêng cho `com.bbk.launcher2.quickstepAppTransition.remote.*` (đã kiểm chứng trên `15.0.1.690`: `remote.b`, `j$c`, `LauncherAppTransition`, mảng `mSpringParams[24]`, lọc target `unfilteredApps`, `IconController`) + tự dò cấu trúc cho các build `15.x` khác.

## 📥 Cài đặt

1. Tải **`OriginGenie-3.2.4-OS5-6-7.apk`** ở [GitHub Releases](https://github.com/huyzxr/OriginGenie-OS6/releases/latest) và cài đặt.
2. Mở **LSPosed → Mô-đun → OriginGenie** → bật module và tích chọn phạm vi **Màn hình chính hệ thống** (máy Nội địa: `com.bbk.launcher2` · máy Quốc tế: `com.android.launcher3` — cả 2 đều tự hiện sẵn trong phạm vi khuyến nghị).
3. Mở ứng dụng **OriginGenie**, chọn hiệu ứng yêu thích rồi bấm **Buộc dừng launcher** ngay trong ứng dụng để áp dụng.

## 🛠️ Build từ mã nguồn

Cần JDK 17+, `apktool`, `aapt2`, và Android SDK (`build-tools 36`, `platforms/android-36` &amp; `android-28`), cùng file APK gốc `OriginGenie-1.8.apk`:

```bash
git clone https://github.com/huyzxr/OriginGenie-OS6.git
cd OriginGenie-OS6
./build.sh /path/to/OriginGenie-1.8.apk
# Sản phẩm: dist/OriginGenie-3.2.4-OS5-6-7.apk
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
