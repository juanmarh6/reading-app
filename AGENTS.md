# Reglas del proyecto reading-app

## Entrega de APKs
- Las APKs solicitadas por el usuario se entregan siempre mediante **GitHub Releases** (`gh release create`), nunca solo como ruta local en disco.
- Pedir una APK (por ejemplo, «dame apk», «saca apk», «genera apk») autoriza publicar la release correspondiente en GitHub.
- Nombra el archivo adjunto siguiendo la convención `reading-app-<tag>-debug.apk`.
- En ramas de feature (no fusionadas en `main`), publica la release marcada como `--prerelease` apuntando al commit/rama actual (ej. `v0.7.0-rc.1` o `v0.6.0-<rama>-rc.1`) sin modificar `main`. En `main`, actualiza versión en `app/build.gradle.kts` si corresponde y publica release estable.
- Incluye siempre en la respuesta el enlace de la GitHub Release y el enlace directo de descarga del `.apk`.
