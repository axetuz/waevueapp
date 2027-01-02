#!/bin/sh
# Debian says "upgrade" and RPM says 1 when a newer version takes the place of this one.
case "$1" in
upgrade | 1) ;;
*) /usr/lib/Waevue/waevue-service uninstall || true ;;
esac
exit 0
