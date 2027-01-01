/*
 * SPDX-License-Identifier: Apache-2.0
 *
 * Copyright 2026 Querqy Contributors
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */
package querqy.regex;

/**
 * The value of a pattern in a {@link RegexMap}, attached to the pattern's accepting NFA states.
 *
 * @param value The value
 * @param groupCount The number of capture groups of the pattern
 * @param ruleId Identifies the pattern within its {@link RegexMap}. Patterns may share a value.
 */
public record RegexEntry<T>(T value, int groupCount, int ruleId) {}
