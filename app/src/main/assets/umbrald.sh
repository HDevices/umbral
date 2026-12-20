#!/system/bin/sh
# ============================================================================
#  Umbral - guardián pasivo (Magisk / root)
# ============================================================================
#  No sondea nada. Se queda bloqueado leyendo el buffer de eventos de logd
#  (logcat -b events) y solo se despierta cuando el sistema registra un
#  cambio de actividad reanudada (wm_set_resumed_activity / am_...).
#
#  Uso:
#    umbrald.sh start|stop|restart|status
#
#  Archivos en /data/adb/umbral:
#    targets   apps vigiladas (una por línea, lo escribe la app)
#    gate      concesión temporal de gracia: "allow <pkg> <epoch>"
#    umbrald.pid / logcat.pid / .stream
#    umbral.log
# ============================================================================

export PATH=/system/bin:/system/xbin:/debug_ramdisk:$PATH
export ANDROID_ROOT=${ANDROID_ROOT:-/system}
export ANDROID_DATA=${ANDROID_DATA:-/data}

DIR=/data/adb/umbral
SELF=$DIR/umbrald.sh
PIDFILE=$DIR/umbrald.pid
LOGCATPIDFILE=$DIR/logcat.pid
LOG=$DIR/umbral.log
TARGETS=$DIR/targets
GATE=$DIR/gate
FIFO=$DIR/.stream

SELF_PKG=com.hdev.umbral
EXTRA_TARGET=com.hdev.umbral.extra.TARGET

log() {
    echo "$(date '+%F %T') $*" >> "$LOG"
}

read_pid() {
    [ -f "$PIDFILE" ] || return 1
    IFS= read -r pid < "$PIDFILE" 2>/dev/null || return 1
    case "$pid" in
        ''|*[!0-9]*) return 1 ;;
    esac
    echo "$pid"
}

is_running() {
    p=$(read_pid) || return 1
    [ -n "$p" ] || return 1
    kill -0 "$p" 2>/dev/null
}

is_target() {
    [ -f "$TARGETS" ] || return 1
    while IFS= read -r t; do
        [ "$t" = "$1" ] && return 0
    done < "$TARGETS"
    return 1
}

kill_logcat() {
    [ -f "$LOGCATPIDFILE" ] || return 0
    IFS= read -r lp < "$LOGCATPIDFILE" 2>/dev/null || lp=""
    case "$lp" in
        ''|*[!0-9]*) ;;
        *) kill "$lp" 2>/dev/null ;;
    esac
    rm -f "$LOGCATPIDFILE"
}

stop_daemon() {
    p=$(read_pid) || p=""
    if [ -n "$p" ]; then
        kill "$p" 2>/dev/null
        i=0
        while [ $i -lt 20 ] && kill -0 "$p" 2>/dev/null; do
            sleep 0.1
            i=$((i + 1))
        done
        if kill -0 "$p" 2>/dev/null; then
            kill -9 "$p" 2>/dev/null
        fi
    fi
    kill_logcat
    rm -f "$PIDFILE" "$FIFO"
    echo "detenido"
}

# ----------------------------------------------------------------------------
#  Bucle del guardián
# ----------------------------------------------------------------------------
LOGCAT_PID=""
cleanup() {
    if [ -n "$LOGCAT_PID" ]; then
        kill "$LOGCAT_PID" 2>/dev/null
        LOGCAT_PID=""
    fi
    rm -f "$FIFO" "$PIDFILE" "$LOGCATPIDFILE"
    log "guardián detenido"
}

run_daemon() {
    mkdir -p "$DIR"
    echo $$ > "$PIDFILE"

    if [ -f "$LOG" ]; then
        sz=$(wc -c < "$LOG" 2>/dev/null)
        case "$sz" in
            ''|*[!0-9]*) sz=0 ;;
        esac
        [ "$sz" -gt 65536 ] && : > "$LOG"
    fi
    log "guardián iniciado (pid $$)"

    rm -f "$GATE" "$FIFO" "$LOGCATPIDFILE"
    if ! mkfifo "$FIFO"; then
        log "error: no se pudo crear la cola fifo"
        rm -f "$PIDFILE"
        exit 1
    fi

    # Solo los eventos que indican qué actividad queda como reanudada.
    # Android 11+ usa wm_*; Android 10 usaba am_*.
    start_ts=$(date '+%m-%d %H:%M:%S.000')
    logcat -b events -v brief -T "$start_ts" \
        '*:S' \
        'wm_set_resumed_activity:V' \
        'am_set_resumed_activity:V' \
        > "$FIFO" 2>>"$LOG" &
    LOGCAT_PID=$!
    echo "$LOGCAT_PID" > "$LOGCATPIDFILE"

    trap 'cleanup; exit 0' TERM INT

    # Abre el extremo de lectura; a partir de aquí read bloquea hasta que logd
    # entrega una línea. En reposo no hay CPU ni despertares periódicos.
    exec < "$FIFO"

    last_pkg=""

    while IFS= read -r line; do
        # Formato: I/tag( pid): [usuario,componente,motivo]
        case "$line" in
            *"["*) rest=${line#*\[} ;;
            *) continue ;;
        esac

        OLDIFS=$IFS
        IFS=,
        set -- $rest
        IFS=$OLDIFS

        user=$1
        comp=""
        for field in "$@"; do
            case "$field" in
                */*) comp=$field; break ;;
            esac
        done

        # Actividad nula (pantalla apagada, transición...): reinicia el estado
        # para que al volver a la app vigilada se pregunte de nuevo.
        if [ -z "$comp" ]; then
            last_pkg=""
            continue
        fi

        pkg=${comp%%/*}
        case "$pkg" in
            ''|*[!A-Za-z0-9_.]*) continue ;;
        esac
        case "$user" in
            ''|*[!0-9]*) user=0 ;;
        esac

        # La propia ventana de Umbral nunca se vigila.
        if [ "$pkg" = "$SELF_PKG" ]; then
            last_pkg=$pkg
            continue
        fi

        # ¿Hay una gracia activa para este paquete? Se consume en el primer
        # evento que lo devuelve a primer plano (el retorno desde la ventana).
        if [ -f "$GATE" ]; then
            gaction=""; gpkg=""; gexp=""
            IFS=' ' read -r gaction gpkg gexp < "$GATE" 2>/dev/null
            now=$(date +%s)
            if [ "$gaction" = "allow" ] && [ "$pkg" = "$gpkg" ] \
                && [ -n "$gexp" ] && [ "$now" -le "$gexp" ] 2>/dev/null; then
                rm -f "$GATE"
                last_pkg=$pkg
                log "gracia consumida por $pkg"
                continue
            fi
            if [ -z "$gexp" ] || [ "$now" -gt "$gexp" ] 2>/dev/null; then
                rm -f "$GATE"
            fi
        fi

        # Solo interesa cuando la app vigilada pasa a primer plano.
        [ "$pkg" = "$last_pkg" ] && continue

        if ! is_target "$pkg"; then
            last_pkg=$pkg
            continue
        fi

        last_pkg=$pkg
        log "umbral: $pkg (user $user)"

        # root (uid 0) está en la lista blanca de BAL del sistema, así que
        # puede lanzar la actividad directamente aunque la app esté en background.
        # stdin/stdout/stderr must go to /dev/null: `am`/`cmd` cambia de dominio
        # SELinux (system_server) y no puede leer la cola ni escribir en
        # /data/adb; si heredara esos descriptores, la transacción falla con
        # "Failed transaction (2147483646)" y la ventana nunca se abre.
        am start -n "$SELF_PKG/.GateActivity" \
            -f 0x10000000 \
            --es "$EXTRA_TARGET" "$pkg" \
            --user "$user" \
            < /dev/null > /dev/null 2>&1 &
    done

    cleanup
}

# ----------------------------------------------------------------------------
#  Interfaz de control
# ----------------------------------------------------------------------------
case "$1" in
    --run)
        run_daemon
        ;;
    start)
        mkdir -p "$DIR"
        if is_running; then
            echo "en ejecución"
            exit 0
        fi
        rm -f "$PIDFILE" "$LOGCATPIDFILE" "$FIFO" "$GATE"
        # Doble fondo + HUP ignorado para sobrevivir al cierre de `su`.
        ( trap '' HUP; "$SELF" --run < /dev/null >> "$LOG" 2>&1 & )
        i=0
        while [ $i -lt 30 ]; do
            if is_running; then
                echo "iniciado"
                exit 0
            fi
            sleep 0.1
            i=$((i + 1))
        done
        echo "no se pudo iniciar"
        tail -n 5 "$LOG" 2>/dev/null
        exit 1
        ;;
    stop)
        stop_daemon
        ;;
    restart)
        stop_daemon > /dev/null
        "$SELF" start
        ;;
    status)
        if is_running; then
            echo "activo"
        else
            echo "detenido"
        fi
        ;;
    *)
        echo "uso: $0 {start|stop|restart|status}"
        exit 1
        ;;
esac
