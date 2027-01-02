package consulo.devkit.intentation;

import com.intellij.java.language.JavaLanguage;
import com.intellij.java.language.psi.*;
import com.intellij.java.language.psi.PsiElementFactory;
import consulo.annotation.access.RequiredReadAction;
import consulo.annotation.component.ExtensionImpl;
import consulo.application.WriteAction;
import consulo.codeEditor.Editor;
import consulo.devkit.localize.DevKitLocalize;
import consulo.devkit.util.PluginModuleUtil;
import consulo.java.language.module.extension.JavaModuleExtension;
import consulo.language.Language;
import consulo.language.ast.ASTNode;
import consulo.language.content.LanguageContentFolderScopes;
import consulo.language.editor.intention.IntentionContext;
import consulo.language.editor.intention.SingleFixIntentionTool;
import consulo.language.psi.*;
import consulo.language.psi.scope.GlobalSearchScope;
import consulo.language.psi.util.PsiTreeUtil;
import consulo.localize.LocalizeValue;
import consulo.module.Module;
import consulo.module.content.ModuleRootManager;
import consulo.module.content.layer.ContentFolder;
import consulo.project.Project;
import consulo.ui.annotation.RequiredUIAccess;
import consulo.virtualFileSystem.VirtualFile;
import consulo.virtualFileSystem.util.VirtualFileUtil;
import consulo.virtualFileSystem.util.VirtualFileVisitor;
import jakarta.annotation.Nonnull;
import org.jspecify.annotations.Nullable;

import java.util.*;

/**
 * @author VISTALL
 * @since 2022-01-15
 */
@ExtensionImpl
public class ExportAllPackagesIntention extends SingleFixIntentionTool {
    @Override
    public String getId() {
        return "consulo.devkit.export.all.packages";
    }

    @Override
    public Language getLanguage() {
        return JavaLanguage.INSTANCE;
    }

    @Override
    public LocalizeValue[] getGroupPath() {
        return new LocalizeValue[]{DevKitLocalize.intentionGroupConsuloDevkit()};
    }

    @Override
    public LocalizeValue getDescription() {
        return DevKitLocalize.intentionExportAllPackagesDescription();
    }

    @Nonnull
    @Override
    public LocalizeValue getName() {
        return DevKitLocalize.intentionExportAllPackagesDisplayName();
    }

    @Override
    @RequiredUIAccess
    @RequiredReadAction
    protected @Nullable LocalizeValue getFixName(IntentionContext context) {
        Project project = context.project();
        Editor editor = context.editor();
        PsiFile psiFile = context.file();
        return findModule(editor, psiFile) != null && PluginModuleUtil.isConsuloOrPluginProject(project, psiFile.getModule())
            ? getName()
            : null;
    }

    @Override
    @RequiredUIAccess
    protected void applyFix(IntentionContext context) {
        Project project = context.project();
        Editor editor = context.editor();
        PsiFile psiFile = context.file();
        PsiJavaModule javaModule = findModule(editor, psiFile);
        if (javaModule == null) {
            return;
        }

        Module module = psiFile.getModule();
        if (module == null) {
            return;
        }

        ContentFolder[] folders = ModuleRootManager.getInstance(module).getContentFolders(LanguageContentFolderScopes.production());

        List<VirtualFile> packageDirectories = new ArrayList<>();
        for (ContentFolder folder : folders) {
            VirtualFile contentFile = folder.getFile();
            if (contentFile == null) {
                continue;
            }

            VirtualFileUtil.visitChildrenRecursively(contentFile, new VirtualFileVisitor<>() {
                @Override
                public boolean visitFile(@Nonnull VirtualFile file) {
                    if (file.isDirectory() && file != contentFile) {
                        packageDirectories.add(file);
                    }
                    return true;
                }
            });
        }

        PsiManager psiManager = PsiManager.getInstance(project);

        Set<String> alreadyExported = new HashSet<>();
        for (PsiPackageAccessibilityStatement statement : javaModule.getExports()) {
            alreadyExported.add(statement.getPackageName());
        }

        Set<String> packages = new TreeSet<>(Comparator.reverseOrder());
        for (VirtualFile packageDirectory : packageDirectories) {
            PsiDirectory directory = psiManager.findDirectory(packageDirectory);
            if (directory == null) {
                continue;
            }

            PsiPackage psiPackage = PsiPackageManager.getInstance(project).findPackage(directory, JavaModuleExtension.class);
            if (psiPackage instanceof PsiJavaPackage psiJavaPackage) {
                PsiClass[] classes = psiJavaPackage.getClasses(GlobalSearchScope.moduleScope(module));
                if (classes.length == 0 || alreadyExported.contains(psiPackage.getQualifiedName())) {
                    continue;
                }

                packages.add(psiPackage.getQualifiedName());
            }
        }

        PsiElementFactory psiElementFactory =
            PsiElementFactory.getInstance(project);
        WriteAction.run(() -> {
            PsiElement anchor = getLastItem(javaModule.getExports());
            if (anchor == null) {
                ASTNode lbrace = javaModule.getNode().findChildByType(JavaTokenType.RBRACE);
                anchor = lbrace == null ? null : lbrace.getPsi();
            }

            if (anchor == null) {
                return;
            }

            for (String aPackage : packages) {
                PsiStatement statement = psiElementFactory.createModuleStatementFromText("exports " + aPackage + ";", psiFile);

                anchor = javaModule.addBefore(statement, anchor);
            }
        });
    }

    private static <T> T getLastItem(Iterable<T> iterable) {
        T element = null;
        for (T t : iterable) {
            element = t;
        }
        return element;
    }

    @RequiredReadAction
    private PsiJavaModule findModule(Editor editor, PsiFile psiFile) {
        PsiElement element = psiFile.getViewProvider().findElementAt(editor.getCaretModel().getOffset());
        if (element == null || PsiUtilCore.getElementType(element) != JavaTokenType.IDENTIFIER) {
            return null;
        }
        return PsiTreeUtil.getParentOfType(element, PsiJavaModule.class);
    }

    @Override
    public boolean startInWriteAction() {
        return false;
    }
}
