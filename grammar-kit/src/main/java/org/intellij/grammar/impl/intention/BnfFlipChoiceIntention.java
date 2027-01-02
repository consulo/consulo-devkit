/*
 * Copyright 2011-present Greg Shrago
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 * http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package org.intellij.grammar.impl.intention;

import consulo.annotation.access.RequiredReadAction;
import consulo.annotation.component.ExtensionImpl;
import consulo.codeEditor.Editor;
import consulo.devkit.localize.DevKitLocalize;
import consulo.language.Language;
import consulo.language.editor.intention.IntentionContext;
import consulo.language.editor.intention.IntentionExample;
import consulo.language.editor.intention.SingleFixIntentionTool;
import consulo.language.psi.PsiElement;
import consulo.language.psi.PsiFile;
import consulo.language.psi.util.PsiTreeUtil;
import consulo.localize.LocalizeValue;
import consulo.project.Project;
import consulo.util.lang.Couple;
import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;
import org.intellij.grammar.BnfFileType;
import org.intellij.grammar.BnfLanguage;
import org.intellij.grammar.psi.BnfChoice;
import org.intellij.grammar.psi.BnfExpression;
import org.intellij.grammar.psi.impl.BnfElementFactory;

import java.util.List;

/**
 * @author Vadim Romansky
 * @author gregsh
 */
@ExtensionImpl
public class BnfFlipChoiceIntention extends SingleFixIntentionTool {
    @Override
    public String getId() {
        return "bnf.flip.choice";
    }

    @Override
    public Language getLanguage() {
        return BnfLanguage.INSTANCE;
    }

    @Override
    public LocalizeValue[] getGroupPath() {
        return new LocalizeValue[0];
    }

    @Override
    public LocalizeValue getDescription() {
        return DevKitLocalize.intentionBnfFlipChoiceDescription();
    }

    @Override
    public List<IntentionExample> getExamples() {
        return List.of(new IntentionExample(
            BnfFileType.INSTANCE,
            DevKitLocalize.intentionBnfFlipChoiceBefore(),
            DevKitLocalize.intentionBnfFlipChoiceAfter()
        ));
    }

    @Nonnull
    @Override
    public LocalizeValue getName() {
        return DevKitLocalize.intentionBnfFlipChoiceName();
    }

    @Override
    @RequiredReadAction
    protected @Nullable LocalizeValue getFixName(IntentionContext context) {
        Editor editor = context.editor();
        PsiFile file = context.file();
        return getArguments(file, editor.getCaretModel().getOffset()) != null ? getName() : null;
    }

    @Override
    @RequiredReadAction
    protected void applyFix(IntentionContext context) {
        Project project = context.project();
        Editor editor = context.editor();
        PsiFile file = context.file();
        final Couple<PsiElement> arguments = getArguments(file, editor.getCaretModel().getOffset());
        if (arguments == null) {
            return;
        }
        PsiElement newFirst = BnfElementFactory.createRuleFromText(project, "a ::=" + arguments.second.getText()).getExpression();
        PsiElement newSecond = BnfElementFactory.createRuleFromText(project, "a ::=" + arguments.first.getText()).getExpression();
        arguments.second.replace(newSecond);
        arguments.first.replace(newFirst);
    }

    @Nullable
    @RequiredReadAction
    private static Couple<PsiElement> getArguments(PsiFile file, int offset) {
        PsiElement element = file.getViewProvider().findElementAt(offset);
        final BnfChoice choice = PsiTreeUtil.getParentOfType(element, BnfChoice.class);
        if (choice == null) {
            return null;
        }
        for (PsiElement cur = choice.getFirstChild(), prev = null; cur != null; cur = cur.getNextSibling()) {
            if (!(cur instanceof BnfExpression)) {
                continue;
            }
            int start = prev == null ? choice.getTextRange().getStartOffset() : prev.getTextRange().getEndOffset();
            int end = cur.getTextRange().getStartOffset();
            if (start <= offset && offset <= end) {
                return prev == null ? null : Couple.of(cur, prev);
            }
            prev = cur;
        }
        return null;
    }

    @Override
    public boolean startInWriteAction() {
        return true;
    }
}
