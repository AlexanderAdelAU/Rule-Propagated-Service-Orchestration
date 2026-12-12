package org.btsn.handlers;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NoSuchElementException;

import org.btsn.utils.OOjdrewAPI;

/**
 * A rule engine for one parsed rule base that remembers the answer to each query.
 *
 * A place's rule base does not change while it is in use (ServiceThread parses a new engine when its Service.ruleml
 * changes), so the same query always has the same solutions. Each jDREW query costs about as much as parsing the rule
 * base (around 10 ms), and a token makes several per place, so the first time a query is asked all its solutions are
 * collected, and later askings replay them. Callers see exactly what jDREW gave: rowData, rowsReturned and hasNext after
 * issueRuleMLQuery and after each nextSolution, and nextSolution past the last solution throws as before.
 */
final class CachedRuleBase extends OOjdrewAPI {

	/** A query with more solutions than this is answered live each time instead of being remembered. */
	static final int MAX_REMEMBERED_SOLUTIONS = 1000;

	/** The engine's state after the query and after each nextSolution. */
	private static final class Answer {
		final List<Object[][]> rows = new ArrayList<>();
		final List<Integer> counts = new ArrayList<>();
		final List<Boolean> more = new ArrayList<>();
	}

	private final Map<String, Answer> answers = new HashMap<>();
	private Answer current;
	private int position;
	private int liveQueries;

	@Override
	public void parseKnowledgeBase(String ruleBase, boolean loadFromFile) {
		answers.clear();
		current = null;
		super.parseKnowledgeBase(ruleBase, loadFromFile);
	}

	@Override
	public void issueRuleMLQuery(String query) {
		Answer answer = answers.get(query);
		if (answer == null && !answers.containsKey(query)) {
			answer = collect(query);
			answers.put(query, answer);   // null: too many solutions to remember
		}
		if (answer == null) {
			liveQueries++;
			current = null;
			super.issueRuleMLQuery(query);
			return;
		}
		current = answer;
		position = 0;
		show();
	}

	@Override
	public void nextSolution() {
		if (current == null) {
			super.nextSolution();
			return;
		}
		if (position + 1 >= current.rows.size()) {
			throw new NoSuchElementException("No further solution");
		}
		position++;
		show();
	}

	/** Number of distinct queries remembered. */
	int rememberedQueries() {
		int n = 0;
		for (Answer a : answers.values()) if (a != null) n++;
		return n;
	}

	/** Number of times a query was answered live because it had too many solutions to remember. */
	int liveQueries() {
		return liveQueries;
	}

	private Answer collect(String query) {
		Answer answer = new Answer();
		super.issueRuleMLQuery(query);
		record(answer);
		while (hasNext) {
			if (answer.rows.size() >= MAX_REMEMBERED_SOLUTIONS) return null;
			super.nextSolution();
			record(answer);
		}
		return answer;
	}

	private void record(Answer answer) {
		Object[][] copy = new Object[rowData.length][];
		for (int i = 0; i < rowData.length; i++) copy[i] = rowData[i].clone();
		answer.rows.add(copy);
		answer.counts.add(rowsReturned);
		answer.more.add(hasNext);
	}

	private void show() {
		Object[][] saved = current.rows.get(position);
		for (int i = 0; i < saved.length; i++) System.arraycopy(saved[i], 0, rowData[i], 0, saved[i].length);
		rowsReturned = current.counts.get(position);
		hasNext = current.more.get(position);
	}
}
