#!/bin/sh
# After the package is installed or updated. Without systemd, in a container for example, the service is
# not started; the package is installed all the same.
if [ -d /run/systemd/system ]; then
	/usr/lib/Waevue/waevue-service install || echo "Waevue: the service was not started" >&2
fi
exit 0
