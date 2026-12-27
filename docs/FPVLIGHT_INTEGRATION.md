# fpvlight: свет, материалы и камера

`assets/shaders/` скопировать в `app/src/main/assets/shaders/`, `java/fpvlight/` в `app/src/main/java/fpvlight/`.

## Что должен дать ваш рендерер
- Меши с атрибутами 0 = position, 1 = normal, 2 = uv (индексы любые). Тангенсы не нужны.
- Текстуры RGBA8 без аппаратного sRGB-декодирования (обычный `GLUtils.texImage2D`), с mipmap. Перевод в linear делает шейдер. Если грузите как `SRGB8_ALPHA8`, уберите `toLinear`.
- UV не переворачивать относительно glTF.
- HDR-буфер RGBA16F с depth, фильтр LINEAR, CLAMP_TO_EDGE.
- Дорогу и траву: те же атрибуты 0 и 2, мировые координаты (плоскость y = 0).
- Метры, Y вверх, масштаб модели равномерный.

## Кадр
```kotlin
// один раз на GL-потоке
val light = SceneLighting(assets).also { it.init() }
// при загрузке модели, на каждый материал
val mat = MaterialRules.build(name, baseTex, normalTex, mrTex, baseFactor,
    roughnessFactor, metallicFactor, alphaMode, alphaCutoff, specularFactor)

// каждый кадр
light.explosion.apply {
    explosion.lightPos.copyInto(position); explosion.lightColor.copyInto(color)
    intensity = explosion.lightIntensity; radius = explosion.lightRadius
    exposureBoost = explosion.exposureBoost
}
light.beginShadowPass(focusX, focusZ)
for (node in nodes) {
    light.shadow.m4("uModel", node.matrix)
    light.shadow.f("uAlphaCutoff", node.material.alphaCutoff)
    // bind node.material.baseTex на unit 0, нарисовать
}
light.endShadowPass()
// bind HDR FBO, viewport, clear
light.clearVehicles()
for (v in nearestVehicles) light.addVehicle(v.x, v.z, v.yaw, v.width, v.length)
light.useGround(viewProj, camPos, roadTex);  // нарисовать дорогу; то же для травы
light.useArmor(viewProj, camPos, roadTex)
for (node in nodes) { light.setModel(node.matrix, vehicleGroundY); light.setMaterial(node.material); /* draw */ }
light.drawSky(invViewProj, camPos)
// взрыв (ExplosionSystem.draw) здесь, в тот же HDR-буфер
// bind экранный FBO
light.drawPost(hdrColorTex, screenW, screenH, timeSeconds)
// OSD поверх
```
`setMaterial` и `setModel` действуют на программу armor, поэтому вызываются только после `useArmor`.

Post заменяет ваш текущий (fisheye, пикселизация, шум, ACES уже внутри): два post подряд не запускать.

## Превью на ПК
`pip install moderngl numpy pillow`, затем
`python3 tools/preview.py model.glb 9.82 out.png 50 55 road.jpg`
`EXPL=1` добавляет свет взрыва.

## Проверено и не проверено
- Шейдеры исполнены на Mesa llvmpipe с вашими пятью GLB.
- Kotlin скомпилирован kotlinc против заглушек Android API, не против Android SDK.
- Не проверено: устройство, Adreno, FPS, интеграция в ваш рендерер, Android-загрузчик текстур.
- В превью земля из шума, не ваша дорога. Техника отмасштабирована по длине, которую вы передаёте.
- Превью дублирует правила `MaterialRules.kt` на Python; меняя одно, меняйте другое.

## Что проверить на телефоне
FPS с техникой на 50 м и вблизи. Если не хватает: shadow 1536 → 1024, затем 3 тапа PCF вместо 5.
Свет взрыва при intensity около 9 заметно высветляет землю; если пересвет, уменьшайте intensity на стороне взрыва.
