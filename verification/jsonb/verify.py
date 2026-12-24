"""Verify JSON-B provider discovery and failure behaviour from released Guiced artifacts.

Resolves two clean runtimes with Maven into a work directory, then runs the smoke application on the module
path and on the class path:

* ``with-provider``: json-representation plus an explicitly declared Eclipse Yasson and Parsson. JsonbBuilder must
  resolve Yasson at the pinned version and bind types, annotations, naming, adapters and errors.
* ``without-provider``: json-representation and the JSON-B API only. No provider may be visible and the API must
  fail with a JsonbException.

The released json-representation artifact does not carry a JSON-B provider. Applications declare their own.
"""
import argparse
import hashlib
import json
import os
import shutil
import subprocess
import sys
from pathlib import Path

HERE = Path(__file__).resolve().parent
SMOKE = 'verification.jsonb.JsonbProviderSmoke'
PROVIDER_JARS = ('yasson-', 'parsson-')

POM = """<project xmlns="http://maven.apache.org/POM/4.0.0"><modelVersion>4.0.0</modelVersion>
<groupId>verification</groupId><artifactId>{name}</artifactId><version>1</version>
<dependencies>
<dependency><groupId>com.guicedee.representations</groupId><artifactId>json-representation</artifactId><version>{guiced}</version></dependency>
<dependency><groupId>jakarta.json.bind</groupId><artifactId>jakarta.json.bind-api</artifactId><version>{api}</version></dependency>
<dependency><groupId>jakarta.json</groupId><artifactId>jakarta.json-api</artifactId><version>{jsonp}</version></dependency>
{provider}</dependencies></project>
"""
PROVIDER = """<dependency><groupId>org.eclipse.yasson</groupId><artifactId>yasson</artifactId><version>{yasson}</version></dependency>
<dependency><groupId>org.eclipse.parsson</groupId><artifactId>parsson</artifactId><version>{parsson}</version></dependency>
"""


def run(command, **options):
    text = ' '.join(str(part) for part in command)
    print('$', text if len(text) < 240 else text[:240] + ' ...', flush=True)
    result = subprocess.run([str(part) for part in command], capture_output=True, text=True, **options)
    sys.stdout.write(result.stdout)
    sys.stderr.write(result.stderr)
    return result


def sha256(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def resolve(args, work, name, provider):
    folder = work / name
    folder.mkdir(parents=True, exist_ok=True)
    pom = POM.format(name=name, guiced=args.guiced, api=args.api, jsonp=args.jsonp,
                     provider=PROVIDER.format(yasson=args.yasson, parsson=args.parsson) if provider else '')
    (folder / 'pom.xml').write_text(pom, encoding='utf-8')
    command = [args.mvn, '-B', '-ntp', '-q', '-f', folder / 'pom.xml', 'dependency:copy-dependencies',
               f'-DoutputDirectory={folder / "lib"}']
    if args.offline:
        command.insert(1, '-o')
    if run(command).returncode:
        raise SystemExit(f'Maven could not resolve {name}')
    jars = sorted((folder / 'lib').glob('*.jar'))
    present = sorted(jar.name for jar in jars if jar.name.startswith(PROVIDER_JARS))
    return folder, jars, present


def main():
    parser = argparse.ArgumentParser(description=__doc__, formatter_class=argparse.RawDescriptionHelpFormatter)
    parser.add_argument('--work', required=True, type=Path, help='Empty or disposable work directory outside the repository')
    parser.add_argument('--guiced', default='2.8.0', help='Released json-representation version')
    parser.add_argument('--api', default='3.0.4', help='Jakarta JSON-B API version')
    parser.add_argument('--jsonp', default='2.1.3', help='Jakarta JSON-P API version')
    parser.add_argument('--yasson', default='3.0.7')
    parser.add_argument('--parsson', default='1.1.9')
    parser.add_argument('--mvn', default=shutil.which('mvn') or 'mvn')
    parser.add_argument('--offline', action='store_true')
    args = parser.parse_args()

    work = args.work.resolve()
    if HERE in work.parents or work == HERE:
        raise SystemExit('Use a work directory outside the repository')
    shutil.rmtree(work, ignore_errors=True)
    work.mkdir(parents=True)

    report = dict(guicedRepresentation=args.guiced, jsonbApi=args.api, jsonpApi=args.jsonp, java=None, runs=[], jars={})
    version = run(['java', '-version'])
    report['java'] = version.stderr.splitlines()[0] if version.stderr else None

    scenarios = {}
    for name, provider in (('with-provider', True), ('without-provider', False)):
        folder, jars, present = resolve(args, work, name, provider)
        scenarios[name] = (folder, jars)
        if provider:
            expected = sorted([f'yasson-{args.yasson}.jar', f'parsson-{args.parsson}.jar'])
            if present != expected:
                raise SystemExit(f'with-provider resolved {present}, expected {expected}')
        elif present:
            raise SystemExit(f'The released json-representation {args.guiced} runtime carries a provider: {present}')
        report['jars'][name] = {jar.name: sha256(jar) for jar in jars
                                if jar.name.startswith(PROVIDER_JARS + ('json-representation-', 'jakarta.json'))}

    module_out, class_out = work / 'out-module', work / 'out-class'
    sources = sorted((HERE / 'src').rglob('*.java'))
    folder, jars = scenarios['with-provider']
    lib = folder / 'lib'
    for output, files, extra in ((module_out, sources, ['--module-path', lib]),
                                 (class_out, [s for s in sources if s.name != 'module-info.java'],
                                  ['-cp', os.pathsep.join(str(jar) for jar in jars)])):
        if run(['javac', '--release', '25', '-d', output, *extra, *files]).returncode:
            raise SystemExit('Smoke sources did not compile')

    failures = []
    for scenario, mode in (('with-provider', 'provider'), ('without-provider', 'missing')):
        folder, jars = scenarios[scenario]
        lib = folder / 'lib'
        arguments = [mode] + ([args.yasson] if mode == 'provider' else [])
        runs = {
            'module-path': ['java', '--module-path', os.pathsep.join([str(module_out), str(lib)]),
                            '-m', f'guiced.representations.jsonb.smoke/{SMOKE}', *arguments],
            'class-path': ['java', '-cp', os.pathsep.join([str(class_out), *(str(jar) for jar in jars)]),
                           SMOKE, *arguments],
        }
        for runtime, command in runs.items():
            result = run(command)
            passed = result.returncode == 0 and f'PASS {mode}' in result.stdout
            report['runs'].append(dict(scenario=scenario, runtime=runtime, mode=mode, exit=result.returncode,
                                       passed=passed, output=result.stdout.strip().splitlines()))
            if not passed:
                failures.append(f'{scenario}/{runtime}')

    (work / 'result.json').write_text(json.dumps(report, indent=2) + '\n', encoding='utf-8')
    print(json.dumps(report['runs'], indent=2))
    if failures:
        raise SystemExit('FAILED: ' + ', '.join(failures))
    print('All 4 runs passed. Report:', work / 'result.json')


if __name__ == '__main__':
    main()
