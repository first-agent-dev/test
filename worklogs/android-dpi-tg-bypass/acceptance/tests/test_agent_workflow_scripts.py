"""Adversarial host tests for agent-facing workflow entrypoints and recovery rules."""
from __future__ import annotations

import os
from pathlib import Path
import shutil
import signal
import subprocess
import sys
import tempfile
import textwrap
import time
import unittest

ROOT = Path(__file__).resolve().parents[4]
SCRIPTS = ROOT / "scripts"
TESTS = ROOT / "worklogs" / "android-dpi-tg-bypass" / "acceptance" / "tests"


def run_git(root: Path, *arguments: str, check: bool = True) -> subprocess.CompletedProcess[str]:
    return subprocess.run(
        ["git", *arguments],
        cwd=root,
        check=check,
        capture_output=True,
        text=True,
    )


def configure_git(root: Path) -> None:
    run_git(root, "config", "user.email", "agent-ops@example.invalid")
    run_git(root, "config", "user.name", "Agent Ops Test")


def initialize_repository(root: Path, branch: str = "main") -> None:
    root.mkdir(parents=True, exist_ok=True)
    run_git(root, "init", "-q", "-b", branch)
    configure_git(root)


def commit_all(root: Path, message: str) -> str:
    run_git(root, "add", "--all")
    run_git(root, "commit", "-qm", message)
    return run_git(root, "rev-parse", "HEAD").stdout.strip()


def create_bare_remote(tmp_path: Path) -> tuple[Path, Path]:
    seed = tmp_path / "seed"
    remote = tmp_path / "origin.git"
    initialize_repository(seed)
    (seed / "tracked.txt").write_text("base\n", encoding="utf-8")
    commit_all(seed, "base")
    run_git(tmp_path, "init", "--bare", "-q", str(remote))
    run_git(seed, "remote", "add", "origin", str(remote))
    run_git(seed, "push", "-q", "origin", "main")
    run_git(remote, "symbolic-ref", "HEAD", "refs/heads/main")
    return seed, remote


def install_fake_setup(root: Path) -> None:
    setup = root / "scripts" / "_setup_local_jvm_env.sh"
    setup.parent.mkdir(parents=True, exist_ok=True)
    setup.write_text("#!/usr/bin/env bash\nset -euo pipefail\necho setup-ran\n", encoding="utf-8")
    setup.chmod(0o755)


def make_fake_gh(bin_dir: Path) -> None:
    bin_dir.mkdir(parents=True, exist_ok=True)
    gh = bin_dir / "gh"
    gh.write_text(textwrap.dedent("""\
        #!/usr/bin/env python3
        import sys
        args = sys.argv[1:]
        if args[:2] == ["repo", "view"]:
            print("first-agent-dev/test")
        elif args[:2] == ["run", "list"]:
            print("987654321")
        elif args[:2] == ["run", "watch"]:
            raise SystemExit(0)
        elif args[:1] == ["api"]:
            print("success")
        else:
            print("unexpected gh arguments:", args, file=sys.stderr)
            raise SystemExit(91)
        """), encoding="utf-8")
    gh.chmod(0o755)


@unittest.skipUnless(os.name == "posix", "agent workflow shell entrypoints are POSIX-only")
class AgentWorkflowScriptsTest(unittest.TestCase):
    def test_gate_add_compatibility_helper_is_read_only_and_uses_current_inventory(self) -> None:
        sys.path.insert(0, str(ROOT / ".github" / "scripts"))
        from summarize_jvm_test_results import discover_source_test_methods

        inventory, errors = discover_source_test_methods(ROOT / "app" / "src" / "test")
        self.assertEqual(errors, [])
        class_name, method = sorted(inventory)[0]
        selector = f"{class_name}#{method}"
        protected = (
            ROOT / ".github" / "workflows" / "android-ci.yml",
            ROOT / ".github" / "scripts" / "summarize_jvm_test_results.py",
        )
        before = [path.read_bytes() for path in protected]
        completed = subprocess.run(
            [sys.executable, str(SCRIPTS / "gate_add.py"), selector],
            cwd=ROOT,
            capture_output=True,
            text=True,
            check=False,
        )
        self.assertEqual(completed.returncode, 0, completed.stdout + completed.stderr)
        self.assertIn("no manual gate registration required", completed.stdout)
        self.assertEqual([path.read_bytes() for path in protected], before)

    def test_gate_add_resolves_nonstandard_fully_qualified_package_without_writing(self) -> None:
        with tempfile.TemporaryDirectory(prefix="agent-gate-add-") as temporary:
            root = Path(temporary)
            (root / "scripts").mkdir()
            (root / ".github" / "scripts").mkdir(parents=True)
            source = root / "app" / "src" / "test" / "kotlin" / "com" / "example" / "SampleTest.kt"
            source.parent.mkdir(parents=True)
            source.write_text(
                "package com.example\nimport org.junit.Test\nclass SampleTest {\n    @Test\n    fun checksCurrentBehavior() {}\n}\n",
                encoding="utf-8",
            )
            validator = root / "scripts" / "gate_add.py"
            summarizer = root / ".github" / "scripts" / "summarize_jvm_test_results.py"
            shutil.copy2(SCRIPTS / "gate_add.py", validator)
            shutil.copy2(ROOT / ".github" / "scripts" / "summarize_jvm_test_results.py", summarizer)
            before = {path: path.read_bytes() for path in (source, validator, summarizer)}

            accepted = subprocess.run(
                [sys.executable, str(validator), "com.example.SampleTest.checksCurrentBehavior"],
                cwd=root,
                capture_output=True,
                text=True,
                check=False,
            )
            rejected = subprocess.run(
                [sys.executable, str(validator), "dev.wrong.SampleTest#checksCurrentBehavior"],
                cwd=root,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(accepted.returncode, 0, accepted.stdout + accepted.stderr)
            self.assertEqual(rejected.returncode, 1)
            self.assertIn("not a declared @Test method", rejected.stderr)
            self.assertEqual({path: path.read_bytes() for path in before}, before)

    def test_mutate_restores_crlf_bytes_and_requires_an_assertion_witness(self) -> None:
        with tempfile.TemporaryDirectory(prefix="agent-mutate-crlf-") as temporary:
            root = Path(temporary)
            (root / "scripts").mkdir()
            shutil.copy2(SCRIPTS / "mutate.py", root / "scripts" / "mutate.py")
            target = root / "source.txt"
            target.write_bytes(b"start\r\nANCHOR\r\nend\r\n")
            target.chmod(0o640)
            (root / "runner.py").write_text(textwrap.dedent("""\
                from pathlib import Path
                import sys
                if b"MUTANT" in Path("source.txt").read_bytes():
                    print("ASSERTION FAILURE: the contract oracle rejected the mutant")
                    raise SystemExit(1)
                raise SystemExit(0)
                """), encoding="utf-8")
            initialize_repository(root)
            commit_all(root, "baseline")
            original = target.read_bytes()
            original_mode = target.stat().st_mode & 0o777

            completed = subprocess.run(
                [
                    sys.executable, "scripts/mutate.py", "--cmd", "python3 runner.py",
                    "--expect-failure-regex", "ASSERTION FAILURE",
                    "--mut", "source.txt|||ANCHOR|||MUTANT",
                ],
                cwd=root,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(completed.returncode, 0, completed.stdout + completed.stderr)
            self.assertIn("M1: KILLED by the expected assertion-failure witness", completed.stdout)
            self.assertEqual(target.read_bytes(), original)
            self.assertEqual(target.stat().st_mode & 0o777, original_mode)
            self.assertFalse((root / ".git" / "arena-mutate-recovery").exists())
            self.assertFalse((root / ".git" / "arena-mutate.lock").exists())

    def test_mutate_does_not_count_compile_or_infrastructure_failure_as_a_kill(self) -> None:
        with tempfile.TemporaryDirectory(prefix="agent-mutate-infra-") as temporary:
            root = Path(temporary)
            (root / "scripts").mkdir()
            shutil.copy2(SCRIPTS / "mutate.py", root / "scripts" / "mutate.py")
            target = root / "source.txt"
            target.write_text("ORIGINAL\n", encoding="utf-8")
            (root / "runner.py").write_text(textwrap.dedent("""\
                from pathlib import Path
                import sys
                if "MUTANT" in Path("source.txt").read_text(encoding="utf-8"):
                    print("COMPILER ERROR: missing SDK; no assertion ran")
                    raise SystemExit(2)
                raise SystemExit(0)
                """), encoding="utf-8")
            initialize_repository(root)
            commit_all(root, "baseline")

            completed = subprocess.run(
                [
                    sys.executable, "scripts/mutate.py", "--cmd", "python3 runner.py",
                    "--expect-failure-regex", "ASSERTION FAILURE",
                    "--mut", "source.txt|||ORIGINAL|||MUTANT",
                ],
                cwd=root,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(completed.returncode, 1)
            self.assertIn("M1: INVALID RED", completed.stderr)
            self.assertIn("INCOMPLETE: invalid mutation run", completed.stderr)
            self.assertEqual(target.read_text(encoding="utf-8"), "ORIGINAL\n")

    def test_mutate_timeout_is_incomplete_not_a_kill_and_restores_source(self) -> None:
        with tempfile.TemporaryDirectory(prefix="agent-mutate-timeout-") as temporary:
            root = Path(temporary)
            (root / "scripts").mkdir()
            shutil.copy2(SCRIPTS / "mutate.py", root / "scripts" / "mutate.py")
            target = root / "source.txt"
            target.write_text("ORIGINAL\n", encoding="utf-8")
            (root / "runner.py").write_text(textwrap.dedent("""\
                import time
                from pathlib import Path
                if "MUTANT" in Path("source.txt").read_text(encoding="utf-8"):
                    time.sleep(10)
                """), encoding="utf-8")
            initialize_repository(root)
            commit_all(root, "baseline")

            completed = subprocess.run(
                [
                    sys.executable, "scripts/mutate.py", "--cmd", "python3 runner.py",
                    "--expect-failure-regex", "ASSERTION FAILURE", "--timeout-seconds", "0.2",
                    "--mut", "source.txt|||ORIGINAL|||MUTANT",
                ],
                cwd=root,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(completed.returncode, 1)
            self.assertIn("command timed out", completed.stdout + completed.stderr)
            self.assertIn("M1: INVALID RED", completed.stderr)
            self.assertEqual(target.read_text(encoding="utf-8"), "ORIGINAL\n")
            self.assertFalse((root / ".git" / "arena-mutate-recovery").exists())

    def test_mutate_recovers_exact_source_after_sigkill(self) -> None:
        with tempfile.TemporaryDirectory(prefix="agent-mutate-kill-") as temporary:
            root = Path(temporary)
            (root / "scripts").mkdir()
            shutil.copy2(SCRIPTS / "mutate.py", root / "scripts" / "mutate.py")
            target = root / "source.txt"
            target.write_bytes(b"ORIGINAL\r\n")
            (root / "runner.py").write_text(textwrap.dedent("""\
                import os
                import signal
                from pathlib import Path
                if b"MUTANT" in Path("source.txt").read_bytes():
                    os.kill(int(os.environ["MUTATE_RUNNER_PID"]), signal.SIGKILL)
                """), encoding="utf-8")
            initialize_repository(root)
            commit_all(root, "baseline")
            original = target.read_bytes()

            process = subprocess.Popen(
                [
                    sys.executable, "scripts/mutate.py", "--cmd", "python3 runner.py",
                    "--expect-failure-regex", "ASSERTION FAILURE",
                    "--mut", "source.txt|||ORIGINAL|||MUTANT",
                ],
                cwd=root,
                stdout=subprocess.PIPE,
                stderr=subprocess.PIPE,
                text=True,
            )
            stdout, stderr = process.communicate(timeout=15)
            self.assertEqual(process.returncode, -signal.SIGKILL, stdout + stderr)
            self.assertIn(b"MUTANT", target.read_bytes())
            self.assertTrue((root / ".git" / "arena-mutate-recovery").is_dir())

            recovery = subprocess.run(
                [sys.executable, "scripts/mutate.py", "--restore-pending"],
                cwd=root,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(recovery.returncode, 0, recovery.stdout + recovery.stderr)
            self.assertIn("INTERRUPTED MUTATION RESTORED", recovery.stdout)
            self.assertEqual(target.read_bytes(), original)
            self.assertFalse((root / ".git" / "arena-mutate-recovery").exists())
            self.assertFalse((root / ".git" / "arena-mutate.lock").exists())

    def test_mutate_sigterm_restores_automatically(self) -> None:
        with tempfile.TemporaryDirectory(prefix="agent-mutate-term-") as temporary:
            root = Path(temporary)
            (root / "scripts").mkdir()
            shutil.copy2(SCRIPTS / "mutate.py", root / "scripts" / "mutate.py")
            target = root / "source.txt"
            target.write_text("ORIGINAL\n", encoding="utf-8")
            marker = root / "mutated.marker"
            (root / "runner.py").write_text(textwrap.dedent(f"""\
                import time
                from pathlib import Path
                if "MUTANT" in Path("source.txt").read_text(encoding="utf-8"):
                    Path({str(marker)!r}).write_text("ready", encoding="utf-8")
                    time.sleep(30)
                """), encoding="utf-8")
            initialize_repository(root)
            commit_all(root, "baseline")

            process = subprocess.Popen(
                [
                    sys.executable, "scripts/mutate.py", "--cmd", "python3 runner.py",
                    "--expect-failure-regex", "ASSERTION FAILURE",
                    "--mut", "source.txt|||ORIGINAL|||MUTANT",
                ],
                cwd=root,
                stdout=subprocess.PIPE,
                stderr=subprocess.PIPE,
                text=True,
            )
            deadline = time.monotonic() + 10
            while time.monotonic() < deadline and not marker.exists() and process.poll() is None:
                time.sleep(0.02)
            self.assertTrue(marker.exists(), "test command never observed the temporary mutant")
            process.send_signal(signal.SIGTERM)
            stdout, stderr = process.communicate(timeout=10)
            self.assertEqual(process.returncode, 128 + signal.SIGTERM, stdout + stderr)
            self.assertEqual(target.read_text(encoding="utf-8"), "ORIGINAL\n")
            self.assertFalse((root / ".git" / "arena-mutate-recovery").exists())
            self.assertFalse((root / ".git" / "arena-mutate.lock").exists())

    def test_restore_env_only_does_not_invoke_git(self) -> None:
        with tempfile.TemporaryDirectory(prefix="agent-restore-env-only-") as temporary:
            root = Path(temporary)
            scripts = root / "scripts"
            scripts.mkdir()
            shutil.copy2(SCRIPTS / "restore.sh", scripts / "restore.sh")
            install_fake_setup(root)
            bin_dir = root / "bin"
            bin_dir.mkdir()
            git_called = root / "git-called"
            fake_git = bin_dir / "git"
            fake_git.write_text(
                f"#!/usr/bin/env bash\nprintf called > {str(git_called)!r}\nexit 99\n",
                encoding="utf-8",
            )
            fake_git.chmod(0o755)
            env = os.environ.copy()
            env["PATH"] = f"{bin_dir}{os.pathsep}{os.environ['PATH']}"

            completed = subprocess.run(
                ["bash", str(scripts / "restore.sh"), "--env-only"],
                cwd=root,
                env=env,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(completed.returncode, 0, completed.stdout + completed.stderr)
            self.assertIn("ENV RESTORE DONE", completed.stdout)
            self.assertIn("setup-ran", completed.stdout)
            self.assertFalse(git_called.exists())

    def test_restore_aborts_actionably_when_session_branch_has_no_remote(self) -> None:
        with tempfile.TemporaryDirectory(prefix="agent-restore-no-remote-") as temporary:
            root = Path(temporary)
            _, remote = create_bare_remote(root)
            work = root / "work"
            run_git(root, "clone", "-q", str(remote), str(work))
            configure_git(work)
            run_git(work, "checkout", "-qb", "arena/restore-test")
            (work / "scripts").mkdir()
            shutil.copy2(SCRIPTS / "restore.sh", work / "scripts" / "restore.sh")
            install_fake_setup(work)
            commit_all(work, "include restore entrypoint")
            head_before = run_git(work, "rev-parse", "HEAD").stdout.strip()

            completed = subprocess.run(
                ["bash", str(work / "scripts" / "restore.sh")],
                cwd=work,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(completed.returncode, 1)
            self.assertIn("no origin/arena/restore-test branch exists", completed.stdout)
            self.assertIn("--env-only", completed.stdout)
            self.assertNotIn("setup-ran", completed.stdout)
            self.assertEqual(run_git(work, "rev-parse", "HEAD").stdout.strip(), head_before)
            self.assertEqual((work / "tracked.txt").read_text(encoding="utf-8"), "base\n")
            self.assertEqual(
                run_git(work, "for-each-ref", "--format=%(refname)", "refs/arena/rescue").stdout.strip(),
                "",
            )

    def test_restore_stashes_dirty_tracked_edits_and_materializes_fetched_branch(self) -> None:
        with tempfile.TemporaryDirectory(prefix="agent-restore-stash-") as temporary:
            root = Path(temporary)
            seed, remote = create_bare_remote(root)
            run_git(seed, "push", "-q", "origin", "HEAD:refs/heads/arena/restore-test")
            work = root / "work"
            run_git(root, "clone", "-q", str(remote), str(work))
            configure_git(work)
            run_git(work, "checkout", "-qb", "arena/restore-test", "origin/arena/restore-test")
            (work / "scripts").mkdir()
            shutil.copy2(SCRIPTS / "restore.sh", work / "scripts" / "restore.sh")
            install_fake_setup(work)
            commit_all(work, "include restore entrypoint")
            run_git(work, "push", "-q", "origin", "HEAD:refs/heads/arena/restore-test")
            local_anchor = run_git(work, "rev-parse", "HEAD").stdout.strip()

            updater = root / "updater"
            run_git(root, "clone", "-q", str(remote), str(updater))
            run_git(updater, "checkout", "-qb", "arena/restore-test", "origin/arena/restore-test")
            configure_git(updater)
            (updater / "tracked.txt").write_text("remote state\n", encoding="utf-8")
            commit_all(updater, "remote update")
            run_git(updater, "push", "-q", "origin", "HEAD:refs/heads/arena/restore-test")

            (work / "tracked.txt").write_text("local independent edit\n", encoding="utf-8")
            completed = subprocess.run(
                ["bash", str(work / "scripts" / "restore.sh")],
                cwd=work,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(completed.returncode, 0, completed.stdout + completed.stderr)
            self.assertIn("tracked edits preserved in:", completed.stdout)
            self.assertIn("local recovery ref (not a branch): refs/arena/rescue/", completed.stdout)
            self.assertIn("setup-ran", completed.stdout)
            self.assertEqual((work / "tracked.txt").read_text(encoding="utf-8"), "remote state\n")
            self.assertIn("local independent edit", run_git(work, "stash", "show", "-p").stdout)
            rescue_refs = run_git(
                work, "for-each-ref", "--format=%(refname)", "refs/arena/rescue"
            ).stdout.strip().splitlines()
            self.assertEqual(len(rescue_refs), 1, rescue_refs)
            self.assertEqual(run_git(work, "rev-parse", rescue_refs[0]).stdout.strip(), local_anchor)
            self.assertEqual(run_git(work, "branch", "--list", "rescue-*").stdout.strip(), "")

    def test_ci_script_first_push_creates_missing_remote_branch(self) -> None:
        with tempfile.TemporaryDirectory(prefix="agent-ci-first-push-") as temporary:
            root = Path(temporary)
            _, remote = create_bare_remote(root)
            work = root / "work"
            run_git(root, "clone", "-q", str(remote), str(work))
            configure_git(work)
            run_git(work, "checkout", "-qb", "arena/ci-first-push")
            (work / "scripts").mkdir()
            shutil.copy2(SCRIPTS / "git_actions_ci.sh", work / "scripts" / "git_actions_ci.sh")
            commit_all(work, "include hosted CI entrypoint")
            bin_dir = root / "bin"
            make_fake_gh(bin_dir)
            env = os.environ.copy()
            env["PATH"] = f"{bin_dir}{os.pathsep}{env['PATH']}"

            completed = subprocess.run(
                ["bash", str(work / "scripts" / "git_actions_ci.sh")],
                cwd=work,
                env=env,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(completed.returncode, 0, completed.stdout + completed.stderr)
            self.assertIn("first push: creating origin/arena/ci-first-push", completed.stdout)
            self.assertIn("CI success", completed.stdout)
            remote_head = run_git(remote, "rev-parse", "refs/heads/arena/ci-first-push").stdout.strip()
            local_head = run_git(work, "rev-parse", "HEAD").stdout.strip()
            self.assertEqual(remote_head, local_head)

    def test_ci_script_refuses_dirty_tracked_worktree_before_any_network_call(self) -> None:
        with tempfile.TemporaryDirectory(prefix="agent-ci-dirty-") as temporary:
            root = Path(temporary)
            _, remote = create_bare_remote(root)
            work = root / "work"
            run_git(root, "clone", "-q", str(remote), str(work))
            configure_git(work)
            run_git(work, "checkout", "-qb", "arena/ci-dirty")
            (work / "scripts").mkdir()
            shutil.copy2(SCRIPTS / "git_actions_ci.sh", work / "scripts" / "git_actions_ci.sh")
            commit_all(work, "include hosted CI entrypoint")
            (work / "tracked.txt").write_text("uncommitted edit\n", encoding="utf-8")
            bin_dir = root / "bin"
            make_fake_gh(bin_dir)
            env = os.environ.copy()
            env["PATH"] = f"{bin_dir}{os.pathsep}{env['PATH']}"

            completed = subprocess.run(
                ["bash", str(work / "scripts" / "git_actions_ci.sh")],
                cwd=work,
                env=env,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(completed.returncode, 2)
            self.assertIn("tracked worktree/index changes are not in", completed.stderr)
            self.assertNotIn("first-agent-dev/test", completed.stdout + completed.stderr)

    def test_ci_path_filters_cover_the_agent_gates_and_classifier(self) -> None:
        workflow = (ROOT / ".github" / "workflows" / "android-ci.yml").read_text(encoding="utf-8")
        classifier = (SCRIPTS / "git_actions_ci.sh").read_text(encoding="utf-8")
        for path in ("scripts/**", "mypy.ini"):
            with self.subTest(path=path):
                self.assertEqual(workflow.count(f'      - "{path}"'), 2)
                shell_pattern = path.replace("**", "*")
                self.assertIn(shell_pattern, classifier)
        self.assertIn("worklogs/android-dpi-tg-bypass/acceptance/run-logs/*", classifier)
        # CI runs the whole gate suite by discovery. Naming this module in the workflow
        # used to be the guarantee; now the guarantee is that discovery is pointed at
        # the directory this file lives in.
        self.assertIn(
            "python3 -m unittest discover -s worklogs/android-dpi-tg-bypass/acceptance/tests",
            workflow,
        )
        self.assertEqual(
            workflow.count("python3 -m unittest discover"),
            1,
            "exactly one discovery command, so no test module can be listed twice",
        )
        self.assertTrue(Path(__file__).resolve().is_file())

    def test_documentation_and_skill_pushes_do_not_spend_runner_minutes(self) -> None:
        """Owner decision: the gate covers code and CI scripts. A skills or notes edit
        cannot change a verdict, so it must not start a hosted run. If either of these
        paths reappears in the workflow, the git_actions_ci.sh classifier has to move
        with it in the same change - hence both are asserted here."""
        workflow = (ROOT / ".github" / "workflows" / "android-ci.yml").read_text(encoding="utf-8")
        classifier = (SCRIPTS / "git_actions_ci.sh").read_text(encoding="utf-8")
        for excluded in (".github/skills/**", "worklogs/android-dpi-tg-bypass/**"):
            with self.subTest(excluded=excluded):
                self.assertNotIn(f'      - "{excluded}"', workflow)
        self.assertNotIn(".github/skills/*", classifier)
        self.assertNotIn("worklogs/android-dpi-tg-bypass/*", classifier)
        # The Python gate tests DO gate, and both sides must agree on that.
        gated = 'worklogs/android-dpi-tg-bypass/acceptance/tests/**'
        self.assertEqual(workflow.count(f'      - "{gated}"'), 2)
        self.assertIn("worklogs/android-dpi-tg-bypass/acceptance/tests/*", classifier)

    def test_local_script_routes_class_diagnostics_without_falling_into_the_full_gate(self) -> None:
        with tempfile.TemporaryDirectory(prefix="agent-test-local-mode-") as temporary:
            root = Path(temporary)
            scripts = root / "scripts"
            scripts.mkdir()
            local_script = scripts / "test_local.sh"
            shutil.copy2(SCRIPTS / "test_local.sh", local_script)
            capture = root / "python-args.txt"
            bin_dir = root / "bin"
            bin_dir.mkdir()
            fake_python = bin_dir / "python3"
            fake_python.write_text(
                """#!/usr/bin/env bash
printf '%s\\n' "$@" > "$PYTHON_ARGS_CAPTURE"
exit 0
""",
                encoding="utf-8",
            )
            fake_python.chmod(0o755)
            env = os.environ.copy()
            env["PATH"] = f"{bin_dir}{os.pathsep}{env['PATH']}"
            env["PYTHON_ARGS_CAPTURE"] = str(capture)

            completed = subprocess.run(
                ["bash", str(local_script), "--jvm-class", "ExampleTest", "pkg.AnotherTest"],
                cwd=root,
                env=env,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(completed.returncode, 0, completed.stdout + completed.stderr)
            self.assertIn("JVM CLASS DIAGNOSTIC OK (not LOCAL GATE OK)", completed.stdout)
            self.assertEqual(
                capture.read_text(encoding="utf-8").splitlines(),
                [str(scripts / "_local_jvm_run.py"), "--class", "ExampleTest", "pkg.AnotherTest"],
            )

            rejected = subprocess.run(
                ["bash", str(local_script), "--jvm-class"],
                cwd=root,
                env=env,
                capture_output=True,
                text=True,
                check=False,
            )
            self.assertEqual(rejected.returncode, 2)
            self.assertIn("--jvm-class requires at least one test class", rejected.stderr)
            self.assertEqual(
                capture.read_text(encoding="utf-8").splitlines(),
                [str(scripts / "_local_jvm_run.py"), "--class", "ExampleTest", "pkg.AnotherTest"],
            )

    def test_local_jvm_runner_fails_on_skips_and_uses_shared_source_discovery(self) -> None:
        runner = (SCRIPTS / "local_jvm" / "stubs" / "TestRunner.kt").read_text(encoding="utf-8")
        backend = (SCRIPTS / "_local_jvm_run.py").read_text(encoding="utf-8")
        self.assertIn("skipped += 1", runner)
        self.assertIn("if (failed > 0 || skipped > 0)", runner)
        self.assertIn("discover_source_test_methods(TESTROOT)", backend)
        self.assertNotIn("min(i + 6", backend)


if __name__ == "__main__":
    unittest.main()
