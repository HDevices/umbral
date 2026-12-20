# Umbral

App Android (Kotlin + Jetpack Compose) con un guardián pasivo para **Magisk/root** que intercepta la apertura de las apps que elijas y muestra una única pregunta antes de entrar:

> **¿A qué vienes?**
> - **A buscar algo** → la app sigue adelante.
> - **A huir de algo** → la app vigilada se cierra y vuelves al inicio.

## Cómo funciona

```
┌──────────────────────────────┐
│  Android / WindowManager     │
│  cambia de actividad         │
└──────────────┬───────────────┘
               │ EventLog (buffer "events" de logd)
               ▼
┌──────────────────────────────┐
│  /data/adb/umbral/umbrald.sh │  ← guardián root (Magisk)
│  read() bloqueado en FIFO    │
│  logcat -b events ...        │
└──────────────┬───────────────┘
               │ solo si el paquete está en targets
               ▼
     am start -n com.hdev.umbral/.GateActivity
               │
               ▼
┌──────────────────────────────┐
│  GateActivity (translúcida)  │
│  ¿A qué vienes?              │
│  [A buscar algo] [A huir...] │
└──────────────────────────────┘
```

### Guardián pasivo (`app/src/main/assets/umbrald.sh`)

- Se queda **bloqueado en `read()`** leyendo el buffer de eventos de `logd` mediante
  `logcat -b events -T <ahora> '*:S' wm_set_resumed_activity:V am_set_resumed_activity:V`.
- No hay bucles de sondeo, `sleep` periódicos, alarmas ni servicios en primer plano.
- `wm_set_resumed_activity` (Android 11+) / `am_set_resumed_activity` (Android 10) se emiten cuando
  el sistema decide qué actividad queda reanudada en primer plano. El guardián solo despierta con
  esas líneas, extrae el paquete y lo compara con `/data/adb/umbral/targets`.
- Mantiene en memoria el último paquete reanudado (`last_pkg`):
  - Si la app vigilada ya estaba en primer plano, no repite la pregunta al cambiar de actividad
    dentro de ella.
  - Si sales a otra app (o al launcher) y vuelves a abrir la vigilada, vuelve a preguntar.
- Arranca solo con el sistema gracias a `/data/adb/service.d/umbral.sh` (mecanismo `service.d` de Magisk).

### Tiempo de gracia

- Al pulsar **A buscar algo**, la app escribe `/data/adb/umbral/gate` con
  `allow <paquete> <epoch>` (8 s de gracia). El siguiente evento que devuelve esa app a primer plano
  consume la gracia y no muestra la ventana, permitiendo que la app continúe.
- Al pulsar **A huir de algo**, se escribe una gracia corta (2 s) para absorber un posible
  `resume` transitorio y se ejecuta `am force-stop` sobre la app vigilada; luego se cierra la ventana.
- Si la gracia caduca sin consumirse, se borra en el siguiente evento.
- Los segundos están en `GateActivity.kt` (`GRACE_SECONDS`, `FLEE_GRACE_SECONDS`).

### Detalles de implementación

- `GateActivity` es translúcida, vive en su propia tarea (`taskAffinity`), no aparece en recientes
  (`excludeFromRecents`, `noHistory`) y no es exportada: solo root (uid 0) puede iniciarla.
- El guardián corre como root; el sistema incluye a `ROOT_UID` en la lista blanca de
  *Background Activity Launch*, por lo que `am start` funciona aunque Umbral esté en segundo plano.
- `Atrás` en la ventana equivale a **A huir de algo**.
- La selección de apps se guarda en `SharedPreferences` y se sincroniza con
  `/data/adb/umbral/targets` (una línea por paquete). Los paquetes se validan con una expresión
  regular antes de usarse en cualquier comando de shell.
- La app pide root a través de `su` (Magisk). No necesita permisos peligrosos ni
  `SYSTEM_ALERT_WINDOW`; solo `<queries>` para listar apps con lanzador en Android 11+.

## Compilar e instalar

Requisitos: Android Studio / JDK del IDE y SDK con `compileSdk 37` (ya configurado en el proyecto).

```bash
./gradlew :app:assembleDebug
adb install -r app/build/outputs/apk/debug/app-debug.apk
```

También puedes abrir el proyecto en Android Studio y pulsar *Run*.

## Uso

1. Abre **Umbral** y concede acceso root. Desde **Magisk 31** ya no existe el diálogo
   emergente de «Superuser request»: hay que concederlo manualmente. Pulsa **Conceder root
   en Magisk** (abre Magisk en la pestaña Superusuario) o hazlo a mano:
   **Magisk → Superusuario → botón + (Grant Superuser) → busca Umbral → toca su fila**.
   Al volver a Umbral el root se detecta automáticamente.
2. Pulsa **Instalar y activar**. Esto:
   - copia `umbrald.sh` a `/data/adb/umbral/umbrald.sh` (modo 755),
   - crea `/data/adb/service.d/umbral.sh` para el arranque automático,
   - escribe la lista de apps vigiladas,
   - inicia el guardián.
3. Activa el interruptor de las apps que quieras vigilar (los cambios se aplican al instante).
4. Abre una app vigilada desde el launcher: aparece la ventana de Umbral.
   - **A buscar algo** → entras en la app.
   - **A huir de algo** → la app se cierra y vuelves al inicio.

Los botones **Detener** y **Desinstalar** están en la tarjeta de estado. Desinstalar elimina
`/data/adb/service.d/umbral.sh` y `/data/adb/umbral`, pero conserva tu selección local de apps.

## Archivos en el dispositivo

| Ruta | Uso |
| --- | --- |
| `/data/adb/umbral/umbrald.sh` | Guardián + interfaz `start/stop/restart/status` |
| `/data/adb/service.d/umbral.sh` | Arranque automático con Magisk |
| `/data/adb/umbral/targets` | Apps vigiladas (una por línea) |
| `/data/adb/umbral/gate` | Gracia temporal `allow <pkg> <epoch>` |
| `/data/adb/umbral/umbral.log` | Registro de disparos y gracia (se recorta a 64 KB al arrancar) |
| `/data/adb/umbral/umbrald.pid`, `logcat.pid`, `.stream` | Estado interno del guardián |

## Depuración

```bash
# Estado del guardián
su -c '/data/adb/umbral/umbrald.sh status'

# Ver los últimos eventos
su -c 'tail -n 30 /data/adb/umbral/umbral.log'

# Ver los eventos que escucha el guardián
su -c "logcat -b events -v brief -s wm_set_resumed_activity am_set_resumed_activity"

# Ver la lista de apps vigiladas
su -c 'cat /data/adb/umbral/targets'

# Probar la ventana manualmente (con root)
su -c 'am start -n com.hdev.umbral/.GateActivity --es com.hdev.umbral.extra.TARGET <paquete> --user 0'
```

Para detenerlo manualmente:

```bash
su -c '/data/adb/umbral/umbrald.sh stop'
su -c '/data/adb/umbral/umbrald.sh start'
```

## Notas y limitaciones

- Requiere root (Magisk) y que `logd` registre los eventos `wm_set_resumed_activity` /
  `am_set_resumed_activity`. Es el comportamiento estándar de AOSP en Android 10–17; algunas ROMs
  muy modificadas podrían cambiar los tags (ajústalos en `umbrald.sh` si hiciera falta).
- Se vigilan apps del usuario actual con lanzador. Las actividades internas de la misma app no
  vuelven a preguntar; volver a la app desde otra app o desde el launcher sí.
- Mientras la ventana está visible, pulsar **Inicio** la oculta/cierra (`noHistory`) y no cierra la
  app de fondo; al reabrir la app vigilada se vuelve a preguntar.
- **A huir de algo** usa `am force-stop`, por lo que la app vigilada se cierra por completo
  (no solo se va al launcher).
- El guardián es un script de shell + `logcat`; en reposo ambos procesos quedan bloqueados en
  lectura sin temporizadores ni sondeos. No es un servicio de Android y no consume batería por
  despertadores periódicos.
- Probado a nivel de compilación y con una simulación del flujo de eventos del guardián; conviene
  hacer una prueba real en el dispositivo rooteado antes de usarlo a diario.
