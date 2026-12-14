/*
 * Copyright 2011-2020 JetBrains s.r.o. Use of this source code is governed by the Apache 2.0 license that can be found in the LICENSE file.
 */
package org.intellij.grammar.analysis;

import consulo.annotation.access.RequiredReadAction;
import consulo.application.util.function.CommonProcessors;
import consulo.language.ast.IElementType;
import consulo.language.psi.PsiElement;
import consulo.language.psi.PsiReference;
import consulo.language.psi.search.ReferencesSearch;
import consulo.language.psi.util.PsiTreeUtil;
import consulo.logging.Logger;
import consulo.util.collection.ContainerUtil;
import consulo.util.collection.JBIterable;
import consulo.util.collection.Sets;
import consulo.util.lang.Pair;
import consulo.util.lang.StringUtil;
import jakarta.annotation.Nonnull;
import jakarta.annotation.Nullable;
import org.intellij.grammar.KnownAttribute;
import org.intellij.grammar.generator.ParserGeneratorUtil;
import org.intellij.grammar.generator.RuleGraphHelper;
import org.intellij.grammar.psi.*;
import org.intellij.grammar.psi.impl.GrammarUtil;
import org.intellij.grammar.psi.impl.GrammarUtil.FakeBnfExpression;

import java.util.*;
import java.util.function.Predicate;

import static consulo.util.collection.ContainerUtil.union;

/**
 * @author gregsh
 */
public class BnfFirstNextAnalyzer {
    private static final Logger LOG = Logger.getInstance("org.intellij.grammar.analysis.BnfFirstNextAnalyzer");

    public static final String MATCHES_EOF = "-eof-";
    public static final String MATCHES_NOTHING = "-never-matches-";
    public static final String MATCHES_ANY = "-any-";

    public static final BnfExpression BNF_MATCHES_EOF = new FakeBnfExpression(MATCHES_EOF);
    public static final BnfExpression BNF_MATCHES_NOTHING = new FakeBnfExpression(MATCHES_NOTHING);
    public static final BnfExpression BNF_MATCHES_ANY = new FakeBnfExpression(MATCHES_ANY);

    private boolean myBackward;
    private boolean myPublicRuleOpaque;
    private boolean myPredicateLookAhead;
    private Predicate<PsiElement> myParentFilter;

    public BnfFirstNextAnalyzer setBackward(boolean backward) {
        myBackward = backward;
        return this;
    }

    public BnfFirstNextAnalyzer setPublicRuleOpaque(boolean publicRuleOpaque) {
        myPublicRuleOpaque = publicRuleOpaque;
        return this;
    }

    public BnfFirstNextAnalyzer setParentFilter(Predicate<PsiElement> parentFilter) {
        myParentFilter = parentFilter;
        return this;
    }

    public BnfFirstNextAnalyzer setPredicateLookAhead(boolean predicateLookAhead) {
        myPredicateLookAhead = predicateLookAhead;
        return this;
    }

    public Set<BnfExpression> calcFirst(@Nonnull BnfRule rule) {
        Set<BnfExpression> visited = new HashSet<>();
        BnfExpression expression = rule.getExpression();
        visited.add(expression);
        return calcFirstInner(expression, new HashSet<>(), visited);
    }

    public Set<BnfExpression> calcFirst(@Nonnull BnfExpression expressions) {
        return calcFirstInner(expressions, new HashSet<>(), new HashSet<>());
    }

    @RequiredReadAction
    public Map<BnfExpression, BnfExpression> calcNext(@Nonnull BnfRule targetRule) {
        return calcNextInner(targetRule.getExpression(), new HashMap<>(), new HashSet<>());
    }

    @RequiredReadAction
    public Map<BnfExpression, BnfExpression> calcNext(@Nonnull BnfExpression targetExpression) {
        return calcNextInner(targetExpression, new HashMap<>(), new HashSet<>());
    }

    @RequiredReadAction
    private Map<BnfExpression, BnfExpression> calcNextInner(
        @Nonnull BnfExpression targetExpression,
        Map<BnfExpression, BnfExpression> result,
        Set<BnfExpression> visited
    ) {
        LinkedList<BnfExpression> stack = new LinkedList<>();
        HashSet<BnfRule> totalVisited = new HashSet<>();
        Set<BnfExpression> curResult = new HashSet<>();
        stack.add(targetExpression);
        main:
        while (!stack.isEmpty()) {
            PsiElement cur = stack.removeLast();
            BnfExpression startingExpr = cur instanceof BnfReferenceOrToken refOrToken ? refOrToken : null;
            PsiElement parent = cur.getParent();
            while (parent instanceof BnfExpression expr && (myParentFilter == null || myParentFilter.test(expr))) {
                curResult.clear();
                PsiElement grandPa = expr.getParent();
                if (grandPa instanceof BnfRule rule && ParserGeneratorUtil.Rule.isExternal(rule)
                    || grandPa instanceof BnfExternalExpression /*todo support meta rules*/) {
                    result.put(BNF_MATCHES_ANY, startingExpr);
                    break;
                }
                else if (expr instanceof BnfSequence sequence) {
                    List<BnfExpression> children = sequence.getExpressionList();
                    int idx = children.indexOf(cur);
                    List<BnfExpression> sublist = myBackward ? children.subList(0, idx) : children.subList(idx + 1, children.size());
                    calcSequenceFirstInner(sublist, curResult, visited);
                    boolean skipResolve = !curResult.contains(BNF_MATCHES_EOF);
                    for (BnfExpression e : curResult) {
                        result.put(e, startingExpr);
                    }
                    if (skipResolve) {
                        continue main;
                    }
                }
                else if (expr instanceof BnfQuantified quantified) {
                    IElementType effectiveType = ParserGeneratorUtil.getEffectiveType(quantified);
                    if (effectiveType == BnfTypes.BNF_OP_ZEROMORE || effectiveType == BnfTypes.BNF_OP_ONEMORE) {
                        calcFirstInner(quantified, curResult, visited);
                        for (BnfExpression e : curResult) {
                            result.put(e, startingExpr);
                        }
                    }
                }
                cur = expr;
                parent = grandPa;
            }
            if (parent instanceof BnfRule rule && (myParentFilter == null || myParentFilter.test(rule)) && totalVisited.add(rule)) {
                for (PsiReference reference : ReferencesSearch.search(rule, rule.getUseScope()).findAll()) {
                    if (reference.getElement() instanceof BnfExpression expr && PsiTreeUtil.getParentOfType(expr, BnfPredicate.class) == null) {
                        BnfAttr attr = PsiTreeUtil.getParentOfType(expr, BnfAttr.class);
                        if (attr == null) {
                            stack.add(expr);
                        }
                        else if (KnownAttribute.getCompatibleAttribute(attr.getName()) == KnownAttribute.RECOVER_WHILE) {
                            result.put(BNF_MATCHES_ANY, startingExpr);
                        }
                    }
                }
            }
        }
        if (result.isEmpty()) {
            result.put(BNF_MATCHES_EOF, null);
        }
        return result;
    }

    @RequiredReadAction
    private Set<BnfExpression> calcSequenceFirstInner(
        List<BnfExpression> expressions,
        Set<BnfExpression> result,
        Set<BnfExpression> visited
    ) {
        boolean matchesEof = !result.add(BNF_MATCHES_EOF);
        boolean pinApplied = false;
        Set<BnfExpression> pinned;
        if (!myBackward) {
            BnfExpression firstItem = ContainerUtil.getFirstItem(expressions);
            if (firstItem == null) {
                return result;
            }
            BnfRule rule = ParserGeneratorUtil.Rule.of(firstItem);
            pinned = new HashSet<>();
            GrammarUtil.processPinnedExpressions(rule, new CommonProcessors.CollectProcessor<>(pinned));
            if (firstItem.getParent() instanceof BnfSequence) {
                for (BnfExpression e : ((BnfSequence)firstItem.getParent()).getExpressionList()) {
                    if (e == firstItem) {
                        break;
                    }
                    pinApplied |= pinned.contains(e);
                }
            }
        }
        else {
            pinned = Collections.emptySet();
        }

        List<BnfExpression> list = myBackward ? ContainerUtil.reverse(expressions) : expressions;
        for (int i = 0, size = list.size(); i < size; i++) {
            if (!result.remove(BNF_MATCHES_EOF)) {
                break;
            }
            matchesEof |= pinApplied;
            BnfExpression e = list.get(i);
            calcFirstInner(e, result, visited, i < size - 1 ? Pair.create(pinned.contains(e), list.subList(i + 1, size)) : null);
            pinApplied |= pinned.contains(e);
        }
        // add empty back if was there before
        if (matchesEof) {
            result.add(BNF_MATCHES_EOF);
        }
        return result;
    }

    @RequiredReadAction
    public Set<BnfExpression> calcFirstInner(BnfExpression expression, Set<BnfExpression> result, Set<BnfExpression> visited) {
        return calcFirstInner(expression, result, visited, null);
    }

    @RequiredReadAction
    public Set<BnfExpression> calcFirstInner(
        BnfExpression expression,
        Set<BnfExpression> result,
        Set<BnfExpression> visited,
        @Nullable Pair<Boolean, List<BnfExpression>> forcedNext
    ) {
        BnfFile file = (BnfFile)expression.getContainingFile();
        if (expression instanceof BnfLiteralExpression) {
            result.add(expression);
        }
        else if (expression instanceof BnfReferenceOrToken) {
            BnfRule rule = file.getRule(expression.getText());
            if (rule != null) {
                if (ParserGeneratorUtil.Rule.isExternal(rule)) {
                    BnfExpression callExpr = ContainerUtil.getFirstItem(GrammarUtil.getExternalRuleExpressions(rule));
                    if (callExpr instanceof BnfReferenceOrToken && file.getRule(callExpr.getText()) == null) {
                        result.add(callExpr);
                        return result;
                    }
                }
                BnfExpression ruleExpression = rule.getExpression();
                if (myPublicRuleOpaque && !ParserGeneratorUtil.Rule.isPrivate(rule) ||
                    !visited.add(ruleExpression)) {
                    if (!(ParserGeneratorUtil.Rule.firstNotTrivial(rule) instanceof BnfPredicate)) {
                        result.add(expression);
                    }
                }
                else {
                    calcFirstInner(ruleExpression, result, visited, forcedNext);
                    boolean removed = visited.remove(ruleExpression);
                    LOG.assertTrue(removed, "path corruption detected: " + ruleExpression.getText());
                }
            }
            else {
                result.add(expression);
            }
        }
        else if (expression instanceof BnfParenthesized) {
            calcFirstInner(((BnfParenthesized)expression).getExpression(), result, visited, forcedNext);
            if (expression instanceof BnfParenOptExpression) {
                result.add(BNF_MATCHES_EOF);
            }
        }
        else if (expression instanceof BnfChoice) {
            boolean matchesNothing = result.remove(BNF_MATCHES_NOTHING);
            boolean matchesSomething = false;
            for (BnfExpression child : ((BnfChoice)expression).getExpressionList()) {
                calcFirstInner(child, result, visited, forcedNext);
                matchesSomething |= !result.remove(BNF_MATCHES_NOTHING);
            }
            if (!matchesSomething || matchesNothing) {
                result.add(BNF_MATCHES_NOTHING);
            }
        }
        else if (expression instanceof BnfSequence) {
            calcSequenceFirstInner(((BnfSequence)expression).getExpressionList(), result, visited);
        }
        else if (expression instanceof BnfQuantified) {
            calcFirstInner(((BnfQuantified)expression).getExpression(), result, visited, forcedNext);
            IElementType effectiveType = ParserGeneratorUtil.getEffectiveType(expression);
            if (effectiveType == BnfTypes.BNF_OP_OPT || effectiveType == BnfTypes.BNF_OP_ZEROMORE) {
                result.add(BNF_MATCHES_EOF);
            }
        }
        else if (expression instanceof BnfExternalExpression) {
            BnfExternalExpression externalExpression = (BnfExternalExpression)expression;
            List<BnfExpression> arguments = externalExpression.getArguments();
            if (arguments.isEmpty() && ParserGeneratorUtil.Rule.isMeta(ParserGeneratorUtil.Rule.of(expression))) {
                result.add(expression);
            }
            else {
                BnfExpression ruleRef = externalExpression.getRefElement();
                Set<BnfExpression> metaResults = calcFirstInner(ruleRef, new LinkedHashSet<>(), visited, forcedNext);
                List<String> params = null;
                for (BnfExpression e : metaResults) {
                    if (e instanceof BnfExternalExpression) {
                        if (params == null) {
                            BnfRule metaRule = (BnfRule)ruleRef.getReference().resolve();
                            if (metaRule == null) {
                                LOG.error("ruleRef:" + ruleRef.getText() + ", metaResult:" + metaResults);
                                continue;
                            }
                            params = GrammarUtil.collectMetaParameters(metaRule, metaRule.getExpression());
                        }
                        int idx = params.indexOf(e.getText());
                        if (idx > -1 && idx < arguments.size()) {
                            calcFirstInner(arguments.get(idx), result, visited, null);
                        }
                    }
                    else {
                        result.add(e);
                    }
                }
            }
        }
        else if ((myBackward || !myPredicateLookAhead) && expression instanceof BnfPredicate) {
            result.add(BNF_MATCHES_EOF);
        }
        else if (expression instanceof BnfPredicate) {
            IElementType elementType = ((BnfPredicate)expression).getPredicateSign().getFirstChild().getNode().getElementType();
            BnfExpression predicateExpression = ParserGeneratorUtil.getNonTrivialNode(((BnfPredicate)expression).getExpression());
            boolean skip = predicateExpression instanceof BnfSequence &&
                ((BnfSequence)predicateExpression).getExpressionList().size() > 1; // todo calc min length ?
            // take only one token into account which is not exactly correct but better than nothing
            Set<BnfExpression> conditions = calcFirstInner(predicateExpression, newExprSet(), visited, null);
            Set<BnfExpression> next;
            List<BnfExpression> externalCond = Collections.emptyList();
            List<BnfExpression> externalNext = Collections.emptyList();
            if (!visited.add(predicateExpression)) {
                skip = true;
                next = Collections.emptySet();
                //result.add(BNF_MATCHES_NOTHING);
            }
            else {
                if (forcedNext == null) {
                    next = calcNextInner(expression, new HashMap<>(), visited).keySet();
                }
                else {
                    next = calcSequenceFirstInner(forcedNext.second, newExprSet(), visited);
                }
                visited.remove(predicateExpression);
                externalCond = filterExternalMethods(conditions);
                externalNext = filterExternalMethods(next);
                if (!skip) {
                    skip = !externalCond.isEmpty();
                }
            }
            Set<BnfExpression> mixed;
            if (elementType == BnfTypes.BNF_OP_AND) {
                if (forcedNext != null && forcedNext.first) {
                    mixed = newExprSet(conditions);
                }
                else if (skip) {
                    mixed = exprSetUnion(next, externalCond);
                    mixed.remove(BNF_MATCHES_EOF);
                }
                else if (!conditions.contains(BNF_MATCHES_EOF)) {
                    if (next.contains(BNF_MATCHES_ANY)) {
                        mixed = newExprSet(conditions);
                    }
                    else {
                        if (externalNext.isEmpty()) {
                            mixed = exprSetIntersection(conditions, next);
                            if (mixed.isEmpty() && !involvesTextMatching(conditions)) {
                                mixed.add(BNF_MATCHES_NOTHING);
                            }
                        }
                        else {
                            mixed = newExprSet(conditions);
                        }
                    }
                }
                else {
                    mixed = newExprSet(next);
                }
            }
            else {
                if (skip) {
                    mixed = exprSetUnion(next, externalCond); // todo shall be actually inverted
                    mixed.remove(BNF_MATCHES_EOF);
                }
                else if (!conditions.contains(BNF_MATCHES_EOF)) {
                    mixed = exprSetDifference(next, conditions);
                    if (mixed.isEmpty() && !involvesTextMatching(conditions)) {
                        mixed.add(BNF_MATCHES_NOTHING);
                    }
                }
                else {
                    mixed = Collections.singleton(BNF_MATCHES_NOTHING);
                }
            }
            result.addAll(mixed);
        }

        return result;
    }

    @RequiredReadAction
    private static List<BnfExpression> filterExternalMethods(Set<BnfExpression> set) {
        if (set.removeIf(o -> "<<eof>>".equals(o.getText()))) {
            set.add(BNF_MATCHES_EOF);
        }
        return JBIterable.from(set).filter(GrammarUtil::isExternalReference).toList();
    }

    @RequiredReadAction
    private static boolean involvesTextMatching(Set<BnfExpression> set) {
        for (BnfExpression o : set) {
            if (o instanceof BnfStringLiteralExpression
                && !RuleGraphHelper.getTokenTextToNameMap((BnfFile)o.getContainingFile())
                    .containsKey(ParserGeneratorUtil.getLiteralValue((BnfStringLiteralExpression)o))) {
                return true;
            }
        }
        return false;
    }

    public Set<String> asStrings(Set<BnfExpression> expressions) {
        Set<String> result = new TreeSet<>();
        for (BnfExpression expression : expressions) {
            result.add(asString(expression));
        }
        return result;
    }

    @Nonnull
    @RequiredReadAction
    public static String asString(@Nonnull BnfExpression expression) {
        if (expression instanceof BnfLiteralExpression) {
            String text = expression.getText();
            return StringUtil.isQuotedString(text) ? '\'' + GrammarUtil.unquote(text) + '\'' : text;
        }
        else if (GrammarUtil.isExternalReference(expression)) {
            return "#" + expression.getText();
        }
        else {
            return expression.getText();
        }
    }

    @Nonnull
    private static Set<BnfExpression> newExprSet() {
        return Sets.newHashSet(ParserGeneratorUtil.textStrategy());
    }

    @Nonnull
    private static Set<BnfExpression> newExprSet(Collection<BnfExpression> expressions) {
        return Sets.newHashSet(expressions, ParserGeneratorUtil.textStrategy());
    }

    @Nonnull
    private static Set<BnfExpression> exprSetUnion(Collection<BnfExpression> a, Collection<BnfExpression> b) {
        Set<BnfExpression> result = newExprSet(a);
        result.addAll(b);
        return result;
    }

    @Nonnull
    private static Set<BnfExpression> exprSetIntersection(@Nonnull Set<BnfExpression> a, @Nonnull Set<BnfExpression> b) {
        Set<BnfExpression> filter = newExprSet(a);
        filter.retainAll(newExprSet(b));
        Set<BnfExpression> result = union(a, b);
        result.retainAll(filter);
        return result;
    }

    @Nonnull
    private static Set<BnfExpression> exprSetDifference(@Nonnull Set<BnfExpression> a, @Nonnull Set<BnfExpression> b) {
        Set<BnfExpression> filter = newExprSet(a);
        filter.removeAll(newExprSet(b));
        Set<BnfExpression> result = union(a, b);
        result.retainAll(filter);
        return result;
    }
}
