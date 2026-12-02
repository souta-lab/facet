#!/usr/bin/env bash
# Run from the checkout root. Preserve every run; the Python/fixture/verdict must all succeed.
set -euo pipefail
case "${1:?usage: run-command-buffer-targets.sh amd|intel NEW_RUN_NAME [fail-immediate-submits]}" in
  amd) node=/dev/dri/by-path/pci-0000:03:00.0-render; gpu='RX 6400'; duration=180 ;;
  intel) node=/dev/dri/by-path/pci-0000:00:02.0-render; gpu='UHD Graphics 630'; duration=480 ;;
  *) exit 2 ;;
esac
name="${2:?a new isolated run name is required}"
[[ "$name" =~ ^[A-Za-z0-9._-]+$ ]] || exit 2
export VK_LAYER_PATH="$PWD/.facet-work/gpu-tools/extracted/usr/share/vulkan/explicit_layer.d"
export VK_LAYER_VALIDATE_SYNC=1
export LD_LIBRARY_PATH="$PWD/.facet-work/gpu-tools/extracted/usr/lib/x86_64-linux-gnu"
mkdir -p .facet-work/sol-command-buffer
harness=.facet-work/sol-command-buffer/$name-harness.properties
printf '%s\n' \
  'vulkanValidation=true' \
  'expectVulkan=true' \
  'expectVulkanTerrain=true' \
  'commandBufferTargets=true' \
  "failImmediateSubmits=${3:-0}" \
  > "$harness"
python3 scripts/prism_validation.py "${FACET_PRISM_INSTANCE:-$HOME/.local/share/PrismLauncher/instances/cleanroom-0.6.13-alpha}" \
  --output ".facet-work/sol-command-buffer/$name-lock.json" \
  --game-dir ".facet-work/runtime/$name" \
  --mod build-1122/build/libs/2.5.12-facet.0.1.0-dev.1/facet-forge-mc1.12.2-2.5.12-facet.0.1.0-dev.1.jar \
  --mod forge122/build/libs/facet-validation-client-2.5.12-facet.0.1.0-dev.1.jar \
  --library .facet-work/runtime/facet-headless-interop/test-libraries/lwjgl-vulkan-3.4.1.jar \
  --harness-file "$harness" \
  --run --validate --duration "$duration" --headless --force-x11 --render-node "$node" --require-gpu "$gpu"
python3 - "$name" <<'PY'
import json, sys
from pathlib import Path
root=Path('.facet-work/runtime')/sys.argv[1]
p=json.loads((root/'validation-process.json').read_text())
d=json.loads((root/'logs/facet-validation.json').read_text())
assert type(p.get('validationExitCode')) is int and p['validationExitCode']==0, p
assert p.get('exitCode')==0 and p.get('fixtureStatus')=='PASSED' and p.get('validationClean') is True and p.get('validationMessageCount')==0, p
assert p.get('gpuRequirementMet') is True, p
assert d.get('commandBufferTargets',{}).get('passed') is True, d.get('commandBufferTargets')
assert d.get('nativeTerrainVerified') is True, d.get('nativeTerrainVerified')
for name in ('facet-command-buffer-main-before.png','facet-command-buffer-main.png','facet-command-buffer-secondary.png','facet-command-buffer-secondary-cleared.png','facet-command-buffer-secondary-depth.png'):
    assert (root/'screenshots'/name).is_file(), name
print(json.dumps({'process':p,'commandBufferTargets':d['commandBufferTargets']},ensure_ascii=False,indent=2))
PY
