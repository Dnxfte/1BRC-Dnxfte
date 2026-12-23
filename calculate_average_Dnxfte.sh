#!/bin/sh
set -eu

exec java -cp target/average-1.0.0-SNAPSHOT.jar dev.morling.onebrc.CalculateAverage_Dnxfte "$@"
