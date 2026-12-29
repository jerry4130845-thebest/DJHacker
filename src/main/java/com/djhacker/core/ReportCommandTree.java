package com.djhacker.core;

import com.mojang.brigadier.Command;
import com.mojang.brigadier.CommandDispatcher;
import com.mojang.brigadier.RedirectModifier;
import com.mojang.brigadier.StringReader;
import com.mojang.brigadier.arguments.StringArgumentType;
import com.mojang.brigadier.builder.LiteralArgumentBuilder;
import com.mojang.brigadier.builder.RequiredArgumentBuilder;
import com.mojang.brigadier.context.CommandContextBuilder;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.brigadier.tree.CommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import java.util.List;
import java.util.Objects;
import java.util.function.Predicate;

/** Production factory shared by client registration and headless Brigadier tests. */
public final class ReportCommandTree {
    @FunctionalInterface
    public interface Executor<S> { int execute(S source, String untrustedTail); }
    private ReportCommandTree() {}

    public static <S> void register(CommandDispatcher<S> dispatcher, List<String> aliases, Executor<S> executor) {
        Objects.requireNonNull(dispatcher);
        Objects.requireNonNull(executor);
        AliasRules.Result normalized = AliasRules.standard().normalize(aliases);
        if (!normalized.valid()) throw new IllegalArgumentException("Invalid command aliases");
        for (String alias : normalized.aliases()) {
            LiteralArgumentBuilder<S> root = new TailBuilder<S>(alias)
                    .executes(context -> executor.execute(context.getSource(), ""));
            root.then(RequiredArgumentBuilder.<S, String>argument("tail", StringArgumentType.greedyString())
                    .executes(context -> executor.execute(context.getSource(),
                            StringArgumentType.getString(context, "tail"))));
            dispatcher.register(root);
        }
    }

    /** Accepted local memory outcomes leave the ORIGINAL native call free to parse/sign/send its unchanged command. */
    public static <S> void registerForwarding(CommandDispatcher<S> dispatcher, List<String> aliases, Executor<S> executor) {
        Objects.requireNonNull(dispatcher);
        Objects.requireNonNull(executor);
        AliasRules.Result normalized = AliasRules.standard().normalize(aliases);
        if (!normalized.valid()) throw new IllegalArgumentException("Invalid command aliases");
        for (String alias : normalized.aliases()) {
            LiteralArgumentBuilder<S> root = new TailBuilder<S>(alias)
                    .executes(context -> continueNativeIfAccepted(executor.execute(context.getSource(), "")));
            root.then(RequiredArgumentBuilder.<S, String>argument("tail", StringArgumentType.greedyString())
                    .executes(context -> continueNativeIfAccepted(executor.execute(context.getSource(),
                            StringArgumentType.getString(context, "tail")))));
            dispatcher.register(root);
        }
    }
    private static int continueNativeIfAccepted(int result) throws CommandSyntaxException {
        // NeoForge 21.1.235 catches this exact checked type and returns false WITHOUT logging the command.
        // No context/input is attached. This is a continuation signal, not an executor failure or a second send.
        if (result > 0) throw CommandSyntaxException.BUILT_IN_EXCEPTIONS.dispatcherUnknownCommand().create();
        return result;
    }

    /** Swallow only whitespace remaining after an exact literal root. */
    private static final class TailLiteral<S> extends LiteralCommandNode<S> {
        private TailLiteral(String literal, Command<S> command, Predicate<S> requirement,
                            CommandNode<S> redirect, RedirectModifier<S> modifier, boolean forks) {
            super(literal, command, requirement, redirect, modifier, forks);
        }
        @Override public void parse(StringReader reader, CommandContextBuilder<S> context)
                throws CommandSyntaxException {
            super.parse(reader, context);
            String remaining = reader.getRemaining();
            if (!remaining.isEmpty() && remaining.chars().allMatch(Character::isWhitespace)) {
                reader.setCursor(reader.getTotalLength());
            }
        }
        /** NeoForge copies through createBuilder().build(); preserve the parse override. */
        @Override public LiteralArgumentBuilder<S> createBuilder() {
            return new TailBuilder<S>(getLiteral()).requires(getRequirement())
                    .forward(getRedirect(), getRedirectModifier(), isFork()).executes(getCommand());
        }
    }

    private static final class TailBuilder<S> extends LiteralArgumentBuilder<S> {
        private TailBuilder(String literal) { super(literal); }
        @Override public LiteralCommandNode<S> build() {
            TailLiteral<S> node = new TailLiteral<>(getLiteral(), getCommand(), getRequirement(),
                    getRedirect(), getRedirectModifier(), isFork());
            for (CommandNode<S> child : getArguments()) node.addChild(child);
            return node;
        }
    }
}
