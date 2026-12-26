const { execFileSync } = require('node:child_process')
const { readFileSync, writeFileSync } = require('node:fs')
const { basename, delimiter, join } = require('node:path')
const { generateSystemPrompt } = require('@openuidev/lang-core')

process.chdir(join(__dirname, '../..'))
const read = file => readFileSync(file, 'utf8')
const target = 'plugins/openui/resources/openui/system-prompt.txt'

// Use the exact Android dependencies resolved by the Debug build, including its Compose runtime.
const settings = read('build/tasks/_androidApp_prepareAndroidDebug/gradle-project/settings.gradle.kts')
const jars = Array.from(settings.matchAll(/"path":"([^"]+)"/g), ([, file]) => file)
  .filter(file => /^(openui-(?:lang|compose|intelligent-ui)|kotlin-stdlib|runtime-android)-\d/.test(basename(file)))
  .map(file => file.endsWith('.aar') ? join(file.slice(0, -4), 'classes.jar') : file)
const version = read('plugins/openui/module.yaml').match(/com.openui:openui-intelligent-ui:([\w.-]+)/)[1]
if (!jars.some(file => file.endsWith(join('openui-intelligent-ui-' + version, 'classes.jar')))) {
  throw Error('Rebuild Android Debug to resolve OpenUI ' + version)
}
const spec = execFileSync('java', ['-cp', jars.join(delimiter), join(__dirname, 'ExportSpec.java')], { encoding: 'utf8' })
const { promptOptions, ...library } = JSON.parse(spec)

function replaceRule(rules, prefix, text) {
  const index = rules.findIndex(rule => rule.startsWith(prefix))
  if (index < 0) throw Error('Review updated SDK rule: ' + prefix)
  rules[index] = text
}

promptOptions.preamble = read(join(__dirname, 'inline.txt')).trim()
promptOptions.examples = promptOptions.examples.map(example =>
  example.replace('\n\nroot =', '\n\n```openui-lang\nroot =') + '\n```')
library.components.Link.description = "Link navigation is unavailable in this chat. Place links in surrounding Markdown."
library.components.Button.description = "icon is a lucide name. Without an action its label fills the draft."
library.components.Form.description = "Groups fields. Once validation succeeds, @ToAssistant inside the form attaches its field values to the draft."
replaceRule(library.componentGroups.find(group => group.name === 'Inputs').notes, '- Every input ',
  "- Every input must change something visible in the card or belong to a Form with a submit Button using @ToAssistant.")
replaceRule(promptOptions.additionalRules, 'Compose the answer like a page',
  "Compose each card like a page: a Title, a short Text, then a mix of blocks that show the content. Row, Grid and Carousel to set things side by side; Badge rows for quick facts; Card only to group a block; Popover for an aside.")
replaceRule(promptOptions.additionalRules, 'Answer with a working tool',
  "When a user needs to explore numbers, choices, lists, steps or a game, make the card work locally. Keep inputs and lists in $variables, compute displayed values with expressions and @functions, and change them with @Set.")
replaceRule(promptOptions.additionalRules, 'Use @ToAssistant only',
  "Use @ToAssistant only for a form submission or a new request that needs a reply. Put the fields and submit button in the same Form. Avoid repeating attached values in the message.")
replaceRule(promptOptions.additionalRules, 'To change a page',
  "For a revised card, initialize its $variables from the latest user-provided values when available. Include every definition again in the new fence.")
replaceRule(promptOptions.additionalRules, 'Answer a plain knowledge',
  "Keep Markdown outside openui-lang fences and return each card as its own complete, self-contained program.")

// The core generator hardcodes standalone output checks and browser actions.
const prompt = generateSystemPrompt({ library, promptOptions })
  .replace(', @OpenUrl', '')
  .replace(/(## Action — Button Behavior\n\n)[\s\S]*?(?=\n\n## Hoisting)/,
    (_, heading) => heading + read(join(__dirname, 'actions.txt')).trim())
  .replace(/Before finishing, walk your output and verify:\n1\..*/,
    'Check every openui-lang fence independently before finishing.\n' +
    '1. Each fence starts with root = Col(...) on its first code line and ends with a closing fence on its own line.')
  .trimEnd() + '\n\n' + read(join(__dirname, 'roleplay.txt')).trim() + '\n'

if (/@OpenUrl|ENTIRE response|Before finishing, walk/.test(prompt) ||
    prompt.split('```openui-lang\nroot =').length !== promptOptions.examples.length + 3) {
  throw Error('Review the inline adaptations for the current generator')
}
if (process.argv.includes('--check')) {
  if (read(target) !== prompt) throw Error('Run npm run generate in app/scripts/openui')
} else {
  writeFileSync(target, prompt)
}
