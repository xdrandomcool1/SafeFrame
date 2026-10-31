# AOSP SurfaceFlinger Integration Architecture (Phase 2)

## 1. Motiváció és Rendszerszintű Előnyök

A normál alkalmazásként futó prototípus (Fázis 1) `MediaProjection` API-t használ, aminek komoly korlátai vannak:
1. **Biztonsági figyelmeztetés:** Minden újraindításkor felhasználói engedélyező dialógust dob.
2. **Értesítési sáv ikon:** Állandó képernyőrögzítés indikátor jelenik meg.
3. **Memória duplikáció és CPU overhead:** A `VirtualDisplay` a képernyőtartalmat másolja egy `ImageReader` felületre, ami másodpercenként több tíz megabájt memóriasávszélességet igényel.
4. **Overlay z-ordering:** Az alkalmazás overlay ablak nem tudja eltakarni a secure surface-eket (pl. banki appok vagy DRM tartalom), és érintéskezelési késleltetést okozhat.

Az **AOSP (Android Open Source Project) rendszerszintű integráció (Fázis 2)** közvetlenül a kompozitálási rétegben (`SurfaceFlinger` / `CompositionEngine`) avatkozik be, így:
* **Zero-Copy adatátvitel:** Az AI közvetlenül az alkalmazások által lefoglalt `GraphicBuffer` / `AHardwareBuffer` memóriájából olvas GPU/NPU-n keresztül.
* **Hardveres maszkolás:** A maszkolás nem külön lebegő ablak, hanem a `SurfaceFlinger` render pipeline-jában egy Skia shader vagy Hardware Composer (HWC) overlay rétegként jelenik meg.
* **Kikerülhetetlen védelem:** A gyermek még csökkentett módban vagy harmadik féltől származó launcherrel sem tudja megkerülni.

---

## 2. Architektúra Diagram

```
+-----------------------------------------------------------+
|               Android Alkalmazások (Apps)                 |
+-----------------------------------------------------------+
                             |
             queueBuffer(sp<GraphicBuffer>)
                             v
+-----------------------------------------------------------+
|               SurfaceFlinger (Native C++)                 |
|                                                           |
|  1. LayerFE / CompositionEngine (Buffer Latch)            |
|  2. Hook: ContentSafetyFilter::evaluateLayer()            |
|       |                                                   |
|       |--- (Aszinkron Zero-Copy Buffer Handle) --------+  |
|       |                                                |  |
|  3. Mask Injection:                                    |  |
|     RenderEngine::drawLayers(with blur/stencil)        |  |
|       ^                                                |  |
|       |                                                |  |
+-------|------------------------------------------------|--+
        |                                                |
        | [Mask BBoxes]                                  |
        |                                                v
+------------------------+             +--------------------+
| Policy Engine Daemon   | <---------- | On-Device NPU/GPU  |
| (com.android.server)   |             | LiteRT Native      |
+------------------------+             +--------------------+
        |
        v
+-----------------------------------------------------------+
|       Hardware Composer (HWC2/3) / Display Controller     |
+-----------------------------------------------------------+
```

---

## 3. SurfaceFlinger Módosítási Pontok

### A. Buffer Latch Hook (`SurfaceFlinger.cpp`)
A `SurfaceFlinger::onMessageReceived` ciklusban a rétegek összeállítása előtt lefogott bufferek közvetlenül elérhetők:
```cpp
// frameworks/native/services/surfaceflinger/SurfaceFlinger.cpp
void SurfaceFlinger::latchAndInspectLayers() {
    for (const auto& layer : mDrawingState.layersSortedByZ) {
        if (!layer->isVisible() || layer->isSecure()) continue;
        
        sp<GraphicBuffer> activeBuffer = layer->getActiveBuffer();
        if (activeBuffer != nullptr) {
            // Aszinkron továbbítás a Safety Engine felé (nem blokkolja a 120Hz VSYNC-et)
            mContentSafetyService->submitBufferForAnalysis(
                layer->getSequence(),
                activeBuffer->getNativeBuffer(),
                layer->getBounds()
            );
        }
    }
}
```

### B. Maszkolás a RenderEngine-ben (`RenderEngine.cpp`)
Amikor a `PolicyEngine` visszajelez egy detektált koordinátát, a `SurfaceFlinger` a `RenderEngine::drawLayers` hívásakor közvetlenül belerajzol egy fragment shader blurt vagy monokróm maszkot a cél render targetbe:
```cpp
// frameworks/native/services/surfaceflinger/CompositionEngine/src/Output.cpp
void Output::applySafetyMasks(renderengine::DisplaySettings& displaySettings) {
    auto masks = mContentSafetyService->getActiveMasksForDisplay(mDisplayId);
    for (const auto& mask : masks) {
        // Blur shader vagy lekerekített téglalap közvetlen rajzolása GPU-n
        renderengine::LayerSettings maskLayer;
        maskLayer.geometry.boundaries = mask.screenBounds.toFloatRect();
        maskLayer.source.solidColor = half4(0.08f, 0.08f, 0.1f, 0.95f);
        maskLayer.alpha = 1.0f;
        displaySettings.extraLayers.push_back(maskLayer);
    }
}
```

---

## 4. Aszinkron VSYNC-Konzisztens Időzítés

A mobil kijelzők ma 60Hz, 90Hz vagy 120Hz frekvencián frissülnek (8.3 ms képkockaidő). Az AI detekció (Tier 1: 3 ms, Tier 2: 15 ms) nem futhat szinkronban a kompozitálással, mert az azonnali mikrolagokat és képkocka-eldobást (jank) eredményezne.

* **Megoldás:** Aszinkron kettős pufferelés.
  * A kompozitor nem vár a neurális hálózatra.
  * Az AI a legutóbbi stabil képkockát elemzi a háttérben futó dedikált NPU szálon.
  * Amikor a detekció elkészül, a kapott Bounding Boxokat az elkövetkező frame-ekre azonnal érvényesíti a `DebounceFilter` simításával.
  * A tipikus reakcióidő 1–2 frame ($16 - 32\text{ ms}$), ami az emberi észlelés szempontjából észrevétlenül gyors, miközben a kijelző 120 FPS-es folyékonysága 100%-ban megmarad!

---

## 5. SELinux és Rendszerbiztonság

A beépülő rendszerszolgáltatás saját domaint kap:
```text
# system/sepolicy/private/content_safety.te
type content_safety, domain, cpusetservice_domain;
type content_safety_exec, exec_type, file_type, system_file_type;

init_daemon_domain(content_safety)

# Engedély a grafikus bufferek olvasására és NPU/GPU eszközök elérésére
allow content_safety surfaceflinger:fd use;
allow content_safety gpu_device:chr_file rw_file_perms;
allow content_safety ion_device:chr_file rw_file_perms;
```
