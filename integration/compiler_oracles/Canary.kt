package query

import kotlin.reflect.full.memberFunctions
import sample.Bridge
import sample.HISTORY

class Canary : Bridge()

// A changed const independently dirties this query, even if a mutant forgot the ancestor lookup.
// The second IC iteration must exercise the same reflection path and publish the new tag.
fun canary() = HISTORY + ":" + Canary::class.memberFunctions.size
