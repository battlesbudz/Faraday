import ast
from pathlib import Path
import tempfile
import unittest

from build_android_sdk import native_directories


SCRIPT = Path(__file__).with_name('build_android_sdk.py')


class AndroidSdkBuildOrdering(unittest.TestCase):
    def test_sampler_contract_is_added_only_after_derivation_and_before_final_receipt(self):
        source = SCRIPT.read_text()
        tree = ast.parse(source)
        main = next(node for node in tree.body if isinstance(node, ast.FunctionDef) and node.name == 'main')
        receipt = next(node for node in main.body if isinstance(node, ast.Assign)
                       and any(isinstance(target, ast.Name) and target.id == 'receipt'
                               for target in node.targets))
        sampler_assignment = next(node for node in ast.walk(main) if isinstance(node, ast.Assign)
                                  and any(isinstance(target, ast.Name) and target.id == 'sampler_checks'
                                          for target in node.targets))
        receipt_update = next(node for node in ast.walk(main) if isinstance(node, ast.Expr)
                              and isinstance(node.value, ast.Call)
                              and isinstance(node.value.func, ast.Attribute)
                              and isinstance(node.value.func.value, ast.Name)
                              and node.value.func.value.id == 'receipt'
                              and node.value.func.attr == 'update')
        writes = [node for node in ast.walk(main) if isinstance(node, ast.Call)
                  and isinstance(node.func, ast.Attribute) and node.func.attr == 'write_text'
                  and isinstance(node.func.value, ast.Name) and node.func.value.id == 'source_receipt']

        self.assertNotIn('sampler_checks', ast.get_source_segment(source, receipt))
        update_source = ast.get_source_segment(source, receipt_update)
        self.assertIn('sampler_dependency_contract', update_source)
        self.assertIn('sampler_dependency_recipe_sha256', update_source)
        self.assertEqual(3, len(writes), 'expect initial, sampler-complete, and Kotlin-complete receipts')
        self.assertLess(sampler_assignment.lineno, receipt_update.lineno)
        self.assertLess(receipt_update.lineno, min(node.lineno for node in writes
                                                   if node.lineno > receipt_update.lineno))
        package_run = next(node for node in ast.walk(main) if isinstance(node, ast.Call)
                           and isinstance(node.func, ast.Name) and node.func.id == 'run'
                           and node.args and isinstance(node.args[0], ast.Name)
                           and node.args[0].id == 'command')
        self.assertLess(max(node.lineno for node in writes), package_run.lineno)

    def test_packager_scans_litert_external_accelerator_output_directory(self):
        with tempfile.TemporaryDirectory() as temp:
            repo = Path(temp)
            directories = native_directories(repo)
            external_gpu = repo / 'bazel-bin/external/litert/litert/runtime/accelerators/gpu'
            self.assertIn(external_gpu, directories)
            self.assertTrue(any(path.is_relative_to(external_gpu) for path in directories))


if __name__ == '__main__':
    unittest.main()
