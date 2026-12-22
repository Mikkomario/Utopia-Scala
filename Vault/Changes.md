# Utopia Vault - List of Changes

## v2.2 (in development)
### Breaking changes
- **LazyDbValue** now extends **Resettable**
- Multiple functions in **References** now yield an **Iterator** where they previously 
  yielded **Iterable** or **CachingSeq**
- The default connection target is now `:mariadb` instead of `:mysql`
### Deprecations
- Deprecated **DatabaseCache** (class); Added new constructors that yield **DbValue** **Cache**s
### Bugfixes
- Fixed a bug that caused `Select.distinctIf(...)` to behave opposite to what was requested
- Bugfix to **TimelineView**'s `.activeDuring(Instant)` function
- **Store** now ensures that input is distinct
- Fixed a bug that caused **References** to sometimes fail after being cleared by **ColumnLengthRules**, for example.
- Added more detailed handling for situations where a table references another table from multiple columns; 
  In these instances, NOT NULL columns are now preferred.
- Added handling for special (buggy) cases, where **ReplaceHandler** can't access the referenced items
- **AccessGrouped** now extends **TargetingGrouped**, as intended
### New features
- Added **DbConfig**, **SystemdDbAuth** and **SetupDbAccess** interfaces for setting up DB access
- Added **SetupDbStructure** for setting up database structure from SQL files
- Added **DbValue** trait
- Added **CanCopyData** trait that's used in **Vault Coder** -generated classes
### New methods
- **Condition** (object)
  - Added `.isNull(ConditionElement)` and `.isNotNull(ConditionElement)`
- **ConditionElement**
  - Added new variants of `.isBetween(...)` and `.notBetween(...)` that support **HasInclusiveEnds**
- **Connection**
  - Added `.test()`
- **DbMap**
  - Added a new index-based constructor
- **Deprecates**
  - Added `.toActiveJoin` to instances which also extend **HasTable**
- **Join**
  - Added `.columns`
- **Row**
  - Added `.contains(Column)`
- **SqlSegment**
  - Added `.readsMultipleTables`
- **StoreResult** (object)
  - Added `.existingOrInsert(...)`
- **Table**
  - Added `.columnNames` and `.containsColumnName(String)`
- **TargetingLike**
  - Added `+(Join)`
### Other changes
- Built with Scala v2.13.18 and JDK 21
- Added automatic joining logic to cases where the two tables/columns reference the same external column
- **AccessGroupedLike** now applies a primary row ID -based default ordering for SELECT queries that apply joins
  - This is in order to ensure that **ParseGroupedRows** receives an ordered iterator
- **TargetingManyRowsLike**'s `.slicesIterator` (extended) function now requires a different class type 
  (the previous was too ambiguous)
  - Removed the `.slicedIterator` -version
- Added optimization to `Condition.indexIn(IterableOnce)` and `.indexNotIn(IterableOnce) `
  for situations where the parameter is of type **HasInclusiveEnds** (e.g. a **NumericSpan**)
- Optimized `.toMultiMap(...)` in **AccessManyColumns**
  - The new implementation also contains an optional `includeDefault: Boolean `-parameter
- **Select** now only includes table names as column-prefixes in cases where column names are ambiguous
- Removed some deprecated functions from **References**

## v2.1 - 15.03.2026
This update focuses on more advanced interfaces:
- **Store** interface received a few updates, adding support for wider ranges of use-cases
- Added lazily polling containers
- Added **DbMap** for lazily accessing values from a specific table in a map-type fashion
### Breaking changes
- **FilterableView**'s required `self` -property is now public instead of protected
  - This will likely cause build errors. However, these should be easily fixed with a simple find-and-replace.
- Refactored **Store** interface to provide functions which don't require existing and inserted types to match. 
  Had to add new generic type parameters to achieve this, which may cause some build errors.
- Separated **ReplaceHandler** and **CanUseReplaceHandler** into separate files. 
  Also extended the interface to support use-cases where an update is more appropriate than replacement.
- **SqlTarget** now requires `joinTypes: Seq[JoinType]`
- `.stream(...)` **AccessManyColumns** now contains an additional optional parameter: `order: Option[OrderDirection]`
- **AccessColumnValueFactory** is now a trait instead of a class
### Deprecations
- Deprecated **Joinable**'s `.where(Condition)` in favor of `.onlyJoinIf(Condition)` 
  (same functionality, different name)
- Deprecated **IntIndexFilterableView** in favor of **IntIndexFilterable**
- Deprecated the previous `.combine(...)` implementation in **SqlSegment**
### Bugfixes
- Fixed `References.replace(...)`
### New features
- Added classes for lazily initializing values from the DB: 
  **LazyDbValue**, **InitializedDbValue**, **LazyDbValueWrapper** and **LazyLookUpDbValue**
- Added a new **DbMap** class for pulling and caching values from a database table
- In **Store**, added support for replacing ID -based deprecation
- Added **TargetingGrouped** -type access traits for use-cases where multiple rows 
  are combined into types other than **Seq**.
- **JoiningDbReader** now supports the addition of new join conditions after instance creation
- Added **StoredId** trait
- Added **Filterable** trait
- Added **ConditionallyJoinable** trait
### New methods
- **AccessColumnValueFactory**
  - Added `.parsingGenericValues` for supporting generic, JSON-based columns
- **AccessColumnValues**
  - Added `.takeMin(Int)(...)`, `.takeMax(Int)(...)` and `.take(Extreme, Int)(...)`
  - Added `.streamAscending(...)`, `.streamDescending(...)` and `.streamOrdered(Extreme, Boolean)(...)`
- **ConditionElement**
  - Added `.within(MayHaveOrderedEnds)` and `.notWithin(...)`
  - Added `.notBetween(...)`
- **DeprecatesAfter**
  - Added `.deprecatedSinceCondition(Instant)`
- **IdOrInserted** (object)
  - Added a new implicit constructor from an existing ID (Int)
  - Added a new constructor that also works for types other than **HasId**
- **IntIndexFilterableView**
  - Added `.withId(ConditionElement)`
- **SqlSegment** (object)
  - Added new `.combine(...)` and `.concat(...)` functions
- **Store**
  - Object
    - Added new "generic" constructor functions that support additional custom construction parameters
  - Trait
    - Added `.keyMapUnique(...)` and `.keyMappedUnique(...)`
- **StoreResult** (object)
  - Added new constructors, including support for types other than those extending **HasId**
- **TargetingManyRowsLike**
  - Added `.pullAndGroupBy(...)`
  - Added `.take(Option)`
- **TargetingTimeline**
  - Added `.chronological` and `.latestToEarliest`
- **TimeDeprecatableView**
  - Added `.deprecatedSince(Instant)`
- **TimelineView**
  - Added `.modifiedSince(Instant)` and `.activeDuring(Instant)` for views that also extend **TimeDeprecatableView**
### Other
- **Table**'s `.toJoinsFrom(...)` now prioritizes the join route based on the type of referencing columns, 
  reference direction and the number of joining tables
- **JoiningDbReader** now uses left joins where the joined (right) reader utilizes them
- **JoinType** now extends **SelfComparable**
- **IdOrInserted** and **StoreResult** no longer require the generic type parameter (A) to be of type **HasId**
- **ConditionElement**'s `.isBetween(HasTwoEnds)` no longer requires the ends to be of type **ConditionElement**
- Improved error messages generated by **ColumnLengthRule**
- Optimized **IntSet**-building in **AccessColumnValues**
- Further optimized `Condition.indexIn(...)`
- Minor optimization in **TargetingManyRowsLike**'s `.toMapBy(...)` implementation
- Internal refactoring within SQL segment combine-logic

## v2.0 - 01.11.2025
This is a very major update, focusing on the following areas:
1. Rewritten low level query execution and row modeling, now supporting streaming database requests
   - In practice, this means that you don't need to pull whole queries into memory at once
2. Solid support for targeting access classes, including better deprecation and new database reader traits
   - The targeting access interfaces are more customizable and concise that their **Access**-based predecessors. 
     These will become the new de-facto standard for database accessing, 
     although support for the older interfaces will also be kept as long as it doesn't conflict with other priorities, 
     or require extensive refactoring.
3. A separate "disconnected" module for use-cases where you need **Storable**, 
  for example, yet don't have database access.
   - We already needed a workaround in **Scribe** and **Metropolis**, so this is a pretty natural development
4. A new **TableColumn** class, extending the possibilities of column-based functions
   - This also affects how references are modeled
5. New error handling interfaces, including different error handling in the low-level query execution
   - This interface functions almost identical to the previous, with an important exception: 
     The default error handling logic is no longer to just ignore errors, but to throw them instead.
6. Support for table aliases, although this feature has not been properly tested
### Breaking changes
- Moved the following classes to a separate module package: `utopia.vault.store`:
  - **HasId**, **FromIdFactory**, **EqualsById**
  - **Stored**, **StoredFromModelFactory**, **StoredModelConvertible**
- Replaced **ReferencePoint** with **TableColumn**
- Multiple breaking changes to **References**
  - `.from(TableColumn)` now yields **Reference** instead of an **Option**
  - from and to -variants now yield **Reference**s instead of **ReferencePoint**s
- **Row** no longer contains references to the read **Table**s
- **Row** no longer contains the `.otherData` property. All read data is mapped to table names, 
  based on the MySQL interface's response
- **Result** and **Row** no longer provide utility functions for accessing table indices
- Modified **Join** constructor to accept **TableColumn** instead of accepting **Table** and **Column** separately
- **ErrorHandling**'s handlers are now of type **ErrorHandler** instead of **ErrorHandlingPrinciple**
- Errors encountered during database query execution are now handled by **HandleError** instead of always rethrown
- The default error handling method is now to rethrow (previously was to ignore)
  - Modify `HandleError.default` to alter this
- Moved **DBException** and **NoConnectionException** to `vault.model.error`
- **Connection** constructor now requires an implicit **Logger**
  - Does not affect use-cases where **ConnectionPool** is utilized
- **SqlValueGenerator** now defines a new abstract function: `conversionFrom(Int)`
- Various improvements to the **Targeted** database access interfaces, some of which are breaking changes
- **VaultContext** now requires a **Logger**, although a default value is also specified
### Deprecations
- Deprecated all previous "streaming" functions in **Connection**, **FromResultFactory**, **FromRowFactory**, 
  **ManyModelAccess**, **ManyColumnAccess** and **RowFactoryView**
  - It is recommended to start using **Connection**'s new `.stream(...)` function instead
    - Advanced streaming functions are available on new **TargetingManyLike** access interfaces
- Deprecated `.tryExec(...)` in **Connection**, as it's mostly redundant
- Deprecated the **QueryIterator** class
  - It is recommended to start using streamed database functions instead, as these are more efficient
- Renamed **Table**'s `.columnWithColumnName(String)` to `.columnWithName(String)` 
  and `.findColumnWithColumnName(String)` to `.findColumnWithName(String)`
- Deprecated **Column**`.columnNameWithTable` in favor of `.sqlName`
- Replaced **Join**'s `.leftColumn` with `.from` and `.rightTable` and `.rightColumn` with `.to`
- Multiple deprecations concerning **FromResultFactory** and **FromRowFactory**
  - Deprecated all previous "streaming" -related functions
  - Deprecated `.all`
  - Renamed `.select` to `.toSelect`
  - Deprecated `.parseIfPresent(Row)` in favor of the new `.tryParse(Row)` implementation
  - In **Result**, deprecated `.parse(FromResultFactory)` and `.parseSingle(FromRowFactory)`
- Deprecated **ErrorHandling** and **ErrorHandlingPrinciple** in favor of **HandleError** and **ErrorHandler**
- Deprecated **Deprecatable**, **TimeDeprecatable**, **NullDeprecatable** and **Expiring** in favor of 
  new **Deprecates**, **DeprecatesAfter**, **DeprecatesAfterDefined** and **DeprecatesIfDefined** traits
- Deprecated **DeletionRule** constructors in favor of new versions which accept **TableColumn**
- Renamed **TimeDeprecatableView**'s `.nonDeprecated` to `.active`
- Note: In a future release, **FromResultFactory** and **Access** classes might be deprecated 
  in favor of newer interfaces
  - In the least, new features will be exclusive to the targeting access classes, and the **DbReader** classes
### New features
- Added `.stream(...)` to **Connection**, which utilizes the new **ResultStream** class
- Added new traits for database-reading and results-parsing, which were handled 
  by **FromResultFactory** variants until this point.
  - These are found under `utopia.vault.nosql.read`
- Added support for table aliases when joining
- Added **Store** interface for inserting new items to the database, while avoiding duplicate entries
- Added **StoreResult** and **IdOrInserted** for wrapping store function results
- Added **HasTables**, **HasTarget**, **HasSelectTarget**, **HasTablesAsTarget**, **HasTableAsTarget**, 
  **SelectsTable** and **SelectsTables** traits for specifying **SqlTarget** and possibly **SelectTarget**
- Added **TableColumn**, which represents a **Column** in a specific **Table**
  - **Table**'s functions now yield **TableColumn**s instead of **Column**s
- Added **FilterableViewWrapper**, **TimeFilterableView** and **IntIndexFilterableView**
- Added **AccessDeprecatingRoot**, **AccessManyDeprecatingRoot** and **AccessOneDeprecatingRoot**
### New methods
- **Column**
  - Added `.sqlName`, `.shortSqlName` and `.sqlDescription`
- **Condition** (object)
  - Added `.indexIn(IterableOnce[Int])` and `.indexNotIn(IterableOnce[Int])`
- **ConditionElement**
  - Added `.notIn(IntSet)`
  - Added `.inIfLimited(IntSet, Int)`
- **DeprecatableView**
  - Added `.active` and `.historical`
- **FilterableView**
  - Added `.orWhere(Condition)`
- **Joinable**
  - Added `.where(Condition)` for constructing conditional joins
- **References**
  - Multiple new methods, including `.findFrom(TableColumn)`
- **Select**
  - New constructors utilizing **TableColumn**
### Other changes
- When converting **Instant**s and **LocalTime**s into SQL values, truncates the values to the previous full second. 
  - This is to avoid instances, for example, where you insert values with timestamp A, 
    yet SELECT ... WHERE timestamp >= A yields 0 rows.
- Rewrote database-query result-processing code to support streaming
  - Standard queries (i.e. `.apply(Statement)`) now utilize streaming, internally
- Column name -based look-up in **Table** is now faster
- **Joinable**`.toJoinFrom(...)` implementations now yield empty **Seq**s if no join is required
- Refactored **Row** to only refer to tables by name
  - This improves **Column**-based value look-up efficiency
  - The `.tableModels` property now contains an empty default value
- Refactored **References**, improving look-up efficiency
- Internal refactoring within **DatabaseReferenceReader**
  - Generated SQL queries are not quite as long anymore
  - The specified tables in `.apply(Iterable)` no longer have to all belong to the same database
- **FromRowFactory**`.tryParse(Row)` now functions exactly as `.parseIfPresent(Row)`
- **ViewManyByIntIds** now only skips **IntSet** conversion for **Set**s and **Pair**s, 
  no longer for other collection types
- **Tables** no longer accepts implicit **ExecutionContext** in its constructor
- **StandardStoredFactory**'s generic type parameter A is now covariant
- Removed some methods and classes that were deprecated in earlier releases

## v1.21 - 26.05.2025
This update improves connection management logic in **ConnectionPool** and
adds a set of (experimental) new database access interfaces.
### Breaking changes
- **ConnectionPool** now requires access to an implicit `ExecutionContext` instance upon construction, 
  but no longer at every method call.
- **NoConnectionException** is no longer a case class
### New features
- Added an experimental new set of database access interface traits & classes
  - These can be found from `utopia.vault.nosql.targeting`
- Added **EqualsById EqualsFunction** object
### New methods
- **ChronoRowFactoryView**
  - Added `.until(Instant)` and `.since(Instant)`
- **Connection**
  - Added `.validate()`
- **References**
  - Added `.linkGraph`, `.reverseLinkGraph` and `.biDirectionalLinkGraph`
- **SelectTarget**
  - Added `.contains(Column)`
### Other changes
- The following functions no longer limit the results to unique **primary** instances: 
  - **FromRowFactory**: `getIncluding(...)`, `getWithColumn(...)`
  - **ManyRowModelAccess**: `pullWithColumn(...)`, `groupByColumn(...)`
- **OrderDirection** now extends **BinarySigned** and **OrderBy** now extends **Reversible**
- Refactored **ConnectionPool**, adding connection validation and better connection reuse logic
- Minor refactoring within **Connection**'s opening & closing logic
- Minor refactoring within **DatabaseCache**

## v1.20.1 - 23.01.2025
This update adds:
- A number of important bugfixes
- Support for queries which pull information from a single additional column
- Better column length rules -import support
### Bugfixes
- Previously column length altering logic would fail with columns that have default values
- Automatically generated joins from a **ReferencePoint** may now include a join from the specified point, 
  when the targeted table is one of the listed options
- **NullDeprecatableView**`.deprecate()` now includes the whole access target, not only the primary table
- **FromRowFactory** would previously consider distinct rows as duplicates in situations 
  where row primary keys were not included in the used select statement.
### New features
- Added **ConsoleCommands**, which provides some utility database commands for command line consoles
- `ColumLengthRules.apply(Path, String)` now also supports length rule files which specify database names
### New methods
- **ConditionElement**
  - Added `.length` for string length-based conditions
  - Added `.in(IntSet, Int)` for generating conditions with a limited number of targeted elements
- **ConnectionPool**
  - Added `.logging(...)`
- **FromRowFactory**
  - Added `.getIncluding(...)` and `.getWithColumn(...)`
- **ManyRowModelAccess**
  - Added `.pullWithColumn(...)` and `.groupByColumn(...)`
- **References**
  - Added `.parentsTree(Table)` for listing references as a tree
  - Added `.replace(...)` for replacing all references made to a database row
### Other changes
- **FromResultFactory**'s `.expandedSelect(...)` now supports inclusion of additional selected items 
  (columns, tables, etc.)

## v1.20 - 04.10.2024
This update adds support for custom selection targets 
(e.g. only pulling columns from a single table, while still targeting multiple tables for conditions, etc.) 
and adds some other optimizations to selects as well.

This update also refactors **FilterableView**, which causes build errors in dependent code. 
These may be resolved using **Vault Coder**'s new upgrade feature.
### Breaking changes
- Multiple changes to **FilterableView**
  - **FilterableView** now extends **ViewFactory**
  - `.filter(Condition)` is now implemented instead of abstract
    - Instead, the subclasses must now specify `.apply(Condition)`
      - This change requires a lot of refactoring, but **Vault-Coder**'s upgrade command can help you with that
- **FromResultFactory** now requires the implementation of `selectTarget: SelectTarget`
  - **FromRowModelFactory** and **CombiningFactoryLike** already implement this, 
    so this addition only affects custom factories not utilizing these traits or their sub-traits. 
- `SqlSegment.combine(...)` now accepts two parameter lists instead of one
  - Also changed the type of the function input from **Tuple** to **Pair**
- Modified generic type parameters in **LatestOrEarliestModelAccess**'s inheritance of **FilterableView**
  - It is quite unlikely that this would negatively affect your code, however
### Deprecations
- Deprecated **SelectDistinct** in favor of `Select.distinct(...)`
- Deprecated `.pullAttribute(String)` in favor of `.pullProperty(String)` in **DistinctReadModelAccess**
### New features
- Added support for custom selection targets in **FromResultFactories**
  - For example, it is now possible to optimize the queries by selecting only specific columns
  - Previous implementation would always select all columns from all targeted tables
- Added **ViewFactory** trait
- Added **ViewManyByIntIds** trait
### New methods
- **ManyModelAccess**
  - Added `.pullDistinct(Column)` and `.findDistinct(Column, Condition)`
- **ConditionElement**
  - Added `.in(IntSet)`
### Other
- Built with Scala v2.13.14
- When accessing data, when the applied condition is always false, skips the query altogether
  - This happens, for example, when using the in-condition with an empty set
- Select statements which target a single table only 
  don't include the name of the targeted table before every column anymore.
- Optimized the row-reading process by adding a check for repeated row entries. 
  - Should reduce memory-usage in one-to-many joined queries. 
- Removed **LatestModelAccessWrapper**, which was deprecated in the previous release
- Internal refactoring within **ManyModelAccess**

## v1.19 - 28.07.2024
This update focuses on the following areas:
- New traits for **Storable** implementations and other interfaces
- Timestamp-based **FromRowFactories**:
  - Added a new version of the **FromRowFactoryWithTimestamps** trait, plus some timestamp-based access utilities
- More intelligent joining logic: Automatically omitting unnecessary joins and adding missing joins
- Select all -statements: Instead of listing all columns, `SELECT *` is utilized more often.
### Breaking changes
- **LatestModelAccess** now extends **FilterableView**
- `.earliest` in **SingleChronoRowModelAccess** now returns an access point, not the pulled item
- In some instances where **Vector** was used, **Seq** is now used
### Deprecations
- Deprecated **FromRowFactoryWithTimestamps** in favor of the new version: **FromTimelineRowFactory**
- Deprecated **SelectAll** in favor of `Select.all(SqlTarget)`
### New features
- Added **VaultContext** and **VaultContextWrapper** traits in order to facilitate Vault-based library creation
- Added **FromIdFactory** and **HasId** traits
- Added **StorableFactory** trait which uses the new **DbPropertyDeclaration** class and 
  facilitates access to database-properties
- Added **HasTable** trait
### New methods
- **ManyModelAccess**
  - Added `.findColumnMap(...)` and `.findColumnMultiMap(...)`
### Other changes
- **View**`.exists(...)` now supports joins
- Joins are now omitted in instances where target already contains the joined table
- Joins now support indirect table references
  - E.g. If table A is joined to table C, but doesn't contain a direct reference to it, finds the shortest route 
    of sequential references so that the two tables may be joined. The result of this may be, for example, A to B to C.
  - Note: This is not supported in column-based joining 
    as that model doesn't have sufficient data for making an indirect reference.
- The Select statement now converts into Select * when all available columns are included in the search

## v1.18 - 22.01.2024
This update focuses on improving grouped (i.e. multi-joined) result parsing.
### Breaking changes
- Renamed **View**`.globalCondition` to `.accessCondition`
- Removed all classes and functions that were deprecated at v1.14 or earlier
### Deprecations
- Deprecated the `.grouped(...)` functions in **Result** in favor of the new, more clear functions
- Deprecated **MultiLinkedFactory** and **PossiblyMultiLinkedFactory** traits since the 
  new **Result** functions offer similar functionality
### New methods
- **DataInserter**
  - Added `.insertFrom(...)`
- **FromRowFactory**
  - Added `.tryParse(Row)` that functions like `.parseIfPresent(Row)`, but assumes that data is found
- **Result**
  - Added multiple advanced row-processing functions:
    - `parseAnd(...)`
    - `combine(...)`
    - `group(...)` and `groupAnd(...)`
    - `deepGroup(...)` and `deepGroupAnd(...)`
### Other changes
- Scala version updated to 2.13.12

## v1.17 - 27.09.2023
This update introduces important bugfixes, as well as better support for DELETE statements.
### Breaking Changes
- `DatabaseTableReader.apply(...)` now accepts a different function for column- to property name -mapping. 
  This is because some mapping logic implementations will need to scan the whole table at once.
  - Also updated the default mapping logic to look for common prefixes between the column names. 
    These prefixes are not included in the resulting property names.
### Deprecations
- Renamed `.putAttribute(...)` to `.putProperty(...)` in **DistinctModelAccess**
### Bugfixes
- Bugfix to conditional join syntax
- Fixed a bug in **ClearOldData** reference processing logic
- Generated alter table -statements now properly wrap the table name in backquotes
### New Features
- Added **DatabaseActionQueue** class
- Added specific table-targeting and joining support to `.delete()` and its variants in **View** 
### New Methods
- **DistinctModelAccess**
  - Added `.clearColumn(...)` and `.clearProperty(...)`
- **View**
  - Added `.deleteNotLinkedTo(...)` and `.forNotLinkedTo(...)` (protected)

## v1.16 - 01.05.2023
While this update focuses on adding new utility functions, 
please note that you will need to perform some refactoring in order to migrate.
### Breaking Changes
- **FilterableView** now requires the implementation of `.self`
- Removed implicit conversions from access points to **Vector** and **Option**
  - While this change may require you to fix a couple of build errors, 
    it will also help you avoid accidental database queries
### Deprecations
- Deprecated **SqlExtensions**
### New Features
- Added **TimeDeprecatableView** and **NullDeprecatableView** in order to make accessing deprecatable items easier
### New Methods
- **ChronoRowFactoryView**
  - Added `.takeLatest(Int)`, `.takeEarliest(Int)` and `.createdDuring(HasInclusiveEnds[Instant])`
- **ConditionElement**
  - Added `.time`
  - Added `.appearsWithin(String)`
- **ManyModelAccess**
  - Added `.toMapBy(...)`, `.pullColumnMap(...)` and `.pullColumnMultiMap(...)`
- **OrderBy**
  - Added `.withDirection(OrderDirection)`, `.ascending` and `.descending`
- **RowFactoryView**
  - Added `.take(Int, OrderBy)`
- **SqlSegment**
  - Added `.mapSql(...)` and `.mergeWith(SqlSegment)(...)`
### Other Changes
- **Value** to **ConditionElement** conversion is now implicitly available, you don't need to 
  import `SqlExtensions._` anymore
- **Storable**`.insert()` now throws if index is not specified in a context where one is required. 
  Previously the insert was simply skipped.

## v1.15 - 02.02.2023
This update focuses mostly on bugfixes and better joining support.  
One neat update is the addition of combinable column length rules.
### Breaking Changes
- The `order: Option[OrderBy] = None` -parameter in **Access**`.findNotLinkedTo(...)` 
  is now the 3rd and not the 2nd parameter.
  - This is unlikely to cause major problems, but should be reviewed
### BugFixes
- **FromRowFactory**, when used with a table that doesn't have a primary column, 
  will no longer reduce the result into a single row.
### New Features
- Added support for conditional joins. See **Join**`.where(Condition)`.
### New Methods
- **Access**
  - Added `.findNotLinkedTo(Table)`
- **Reference**
  - Added `.reverse`
  - Added functions for converting references to joins
- **References**
  - Added functions that produce reference-based graphs
### Other Changes
- When loading column length rules from json, multiple rules may now be combined by separating them with "` or `" 
  (without quotation marks). This means that the second rule will kick in if the application of the first rule fails. 
    - For example, `"expand to 255 or crop"` will primarily attempt to make the column larger, but at will rather crop 
    input that's longer than 255 characters.
- **References** object now returns **CachingSeq** instead of **Set** in many functions
- `.segment` in **Condition** is now public instead of private

## v1.14 - 02.10.2022
This update adds a number of functions to access points that utilize ordering, i.e. different variants of 
min and max -accessing.
### Breaking Changes
- **SingleChronoRowModelAccess**`.latest` now returns an access-point, not the read item
### Deprecations
- In **SingleAccess**
  - Deprecated the `.first(...)` -variants in favor of `.firstUsing(...)` and `.findFirstUsing(...)`
  - Deprecated the `.top(...)` -variants in favor of `.topBy(...)`
  - Deprecated some `.maxBy(...)` and `.minBy(...)` variants
### New Features
- Added new **Log ErrorHandlingPrinciple**
- Added a constructor to **LatestModelAccess**
- **SingleAccess** max & min -functions now support joining
### New Methods
- **SingleModelAccess**
  - Added multiple new methods for reading max/min column values
### Other Changes
- **ConnectionPool** now terminates all unused connections when the connection closing thread is interrupted 

## v1.13 - 18.08.2022
This update reflects changes in **Flow** v1.16
### Breaking Changes
- `ClearOldData.daily(...)` and `ClearUnreferencedData.loopDailyFrom(...)` now require an implicit **Logger** parameter
### New Methods
- **ColumnLengthRule**
  - Added `.recoverWith(ColumnLengthRule)`
### Bugfixes
- Expanded `ColumnLengthRules.loadFrom(...)` logic to support current (v1.5) **Vault Coder** syntax

## v1.12.1 - 06.06.2022
This update contains major bugfixes that fix problems introduced in v1.12 update 
and also some older bugs appearing in edge-cases.

In addition, new utility features were added. Most importantly column maximum length customization support, 
better support for timestamped item access and support for joins when pulling column data.
### Deprecations
- Deprecated **NullDeprecatable**`.idColumn` in favor of `.index`
### New Features
- Added **ChronoRowFactoryView** and **SingleChronoRowModelAccess** traits which wrap a **FromRowFactoryWithTimestamp** 
  factory and provide utility functions accordingly
- You may now customize column maximum length handling logic via `ColumnLengthRules.loadFrom(...)`
  - (Added a new variation of the `.loadFrom(...)` method)
### Bugfixes
- Fixed an issue where column length limits would throw every time an empty value was being inserted
- Fixed an issue where `globalCondition` was not applied to `readColumn(...)` in **ModelAccess**
### Other Changes
- You can now apply joins to `.pullColumn(Column)` in **DistinctReadModelAccess**
- **NullDeprecatable** now extends **Indexed**
- Updated how database selection is managed in **Connection**

## v1.12 - 27.01.2022
This update contains a major refactoring of the factory and access traits, as well as some important fixes. 
New important features include database events (triggers).
### Scala
This module now uses Scala v2.13.7
### Breaking Changes
- **DistinctModelAccess** no longer requires property `defaultOrdering`. 
  - This property is now read from the associated **Factory** (new property).
- **Access**`.read(...)` now accepts two more parameters (`joins` and `joinType`)
  - This also applies to `readColumn` in **ModelAccess**
- Changed constructor parameter ordering in **Column**. Also added new optional parameter **LengthLimit**. 
- Added a new constructor parameter to **SqlSegment**
- SqlTarget trait now requires properties `.databaseName` and `.tables`
- Changed **ClearUnreferencedData** constructor
### Deprecations
- Deprecated multiple **FromResultFactory** and **FromRowFactory** methods in favor of renamed, and sometimes extended, 
  versions.
### New Features
- Added database update events (on data insertions, updates and deletions)
  - See **Triggers** for more information
- Added column length limit management to **Insert** and **Update** (See **ColumnLengthRules**)
- **ClearUnreferencedData** now accepts a set of tables to ignore when checking for references, which is useful for 
  more customized use-cases
### New Methods
- **ConditionElement**
  - Added `.notIn(Iterable)`
### Bugfixes
- `.nonDeprecatedCondition` in **Expiring** was the complete opposite of what it should have been - now fixed
- `USE <databaseName>;` -statement was missing from database connection opening - added
### Other Changes
- `.createDatabase(...)` in **Connection** now accepts optional default character set and default collate -parameters
- ConnectionSettings scaladoc was misleading in terms of proposed character set. 
  Now correctly proposes `utf8` and not `UTF-8`

## v1.11.1 - 04.11.2021
Supports changes in Flow v1.14

## v1.11 - 18.10.2021
This update changes how **SingleIdModelAccess** works, making it a trait and easier to extend, although unfortunately 
breaking the existing sub-classes in the process. Besides this update, there are some internal logic optimizations to 
**Table** and **FromRowFactory** classes.
### Breaking Changes
- **SingleIdModelAccess** is now a trait and not a class
  - This will break the existing `extends` -statements and require a new idValue -property from the extending classes
### New Features
- Added **SingleIntIdModelAccess** trait, which is a version of **SingleIdModelAccess** that is less generic and 
  easier to implement (if you use integers as row ids)
### New Methods
- **NullDeprecatable**
  - Added `.deprecatedCondition`
### Other Changes
- **FromRowFactory** now filters out duplicate rows (based on row primary keys) before parsing them
- **Table** now uses a Map internally for matching property names to columns. The matching is also now case-insensitive.

## v1.10 - 3.10.2021
This update contains some package-related refactoring, as well as refactoring based on the latest **Flow** changes. 
Unfortunately this means that you will most likely also have to do some refactoring on your end. Besides this, 
new deprecation support was added based on traits that previously existed on the **Utopia Citadel** module. These 
are now more widely available.
### Breaking Changes
- Moved the **DataInserter** trait from `utopia.vault.model.template` to `utopia.vault.nosql.storable`
- **References**`.columnsBetween(Table, Table)` and `.connectionBetween(Table, Table)` now return 
  **Pair**s instead of tuples.
  - Also includes additional method variants
  - This change is quite unlikely to require major refactoring
### New Features
- Added **TimeDeprecatable**, **NullDeprecatable**, **Expiring** and **DeprecatableAfter** from the **Citadel** module
  - These allow for easier deprecation implementation in storable factories
### New Methods
- **Table**
  - `.validate(Model)` - shorter version for writing `.requirementsDeclaration.validate(...).toTry`
### Other Changes
- **Reference** now uses **Pair** internally instead of two separate **ReferencePoint**s. 
  The interface remains largely the same, however.

## v1.9 - 4.9.2021
This update mostly contains some non-breaking refactoring and utility updates. However, the bugfix to the `exists` 
function in **FactoryView** / **View** is of major importance. I do recommend applying this update on a high priority.
### Breaking Changes
- **UniqueModelAccess** trait no longer defines the index property. This property had naming conflicts with 
  the **Indexed** trait.
- **View** trait now requires `target: SqlTarget` property. In most cases this shouldn't cause a build 
  error since most of the utilized sub-traits of this trait already required that property.
### New Methods
- **View**
  - `.contains(Column)` and `.containsNull(Column)` for checking if an accessible column is null or not
    - Variation based on these: `.containsAttribute(String)` and `.containsNullAttribute(String) `
### Bugfixes
- `View.exists` now properly takes the `.globalCondition` property into account whereas the previous implementation 
  (in **FactoryView** didn't)
  - **This is a very important bugfix** since the previous bug can cause all kinds of logic errors.
### Other Changes
- Moved some methods, like `.exists`, `.isEmpty` and `.delete()` from sub-traits of **View** to the **View** trait.
- Moved the `.find(Condition, Option[OrderBy])` -method from **SingleAccess** and **ManyAccess** to **Access**.

## v1.8 - 13.7.2021
This update adds some long-delayed refactorings on project package structure and is therefore 
quite error-inducing. However, this adds a lot of traits that reduce the need for copying and pasting and 
simplify your code a lot when utilized. Most important of these updates are the new **LinkedFactory** traits, 
and the new **View** traits.
### Breaking Changes
- Refactored package structure in nosql package (access & factory packages)
- **DistinctModelAccess** now requires computed property: `defaultOrdering: Option[OrderBy]`
- **SingleAccess** and **ManyAccess** no longer extends **FilterableAccess**
- **MultiLinkedFactory** trait now requires implementation of `.isAlwaysLinked: Boolean` 
  instead of `.joinType`
- **MultiLinkedFactory** now expects a **Vector** and not just a **Seq** in `.apply(...)`
- **DeletionRule** no longer uses optional duration as standard live duration and only supports 
  finite durations in conditional live durations
### Deprecations
- Deprecated **Extensions** object in utopia.vault.sql package. 
  Identical **SqlExtensions** object should be used instead.
- Deprecated **FilterableAccess**, **UnconditionalAccess**, **NonDeprecatedAccess** and **RowModelAccess** 
  in favor of new **View**-based traits
### New Features
- Added **ClearUnreferencedData** class for easier deletion of rows that are not referenced by other tables
- Added combining factory traits (based on linked factories) that make linked factory implementation 
  even more streamlined in cases where two factory implementations are combined
- Added **View** traits that can be extended by various **Access** classes or classes that function like 
  **Access** points without providing read access to data. The new **View** classes make it easier to 
  apply additional traits to **Access** classes because they don't take that many type parameters (1 at most)
- Added **ColumnAccess** that works like **IdAccess**, except that it allows one to access different columns
- Added **DistincReadModelAccess** trait that provides access to .pull -methods without requiring 
  .put method support
- Added **LatestModelAccess** trait that works like **UniqueModelAccess**, except that it targets 
  the latest row and doesn't support .put methods
- Added **FilteredAccess** trait to simplify the creation of nested access points
### New Methods
- Linked factory classes got a few new methods since they now extend the new **LinkedFactoryLike** trait
- **ClearOldData**.type
  - Added `.once(...)` and `.dailyLoop(...)` functions to make the use of this class easier
- **FromResultFactory**
  - `.getManyWithJoin(...)`
- **FromRowFactory**
  - `.getWithJoin(...)`
### Other Changes
- Added **SqlExtensions** object, which is a copy of the **Extensions** object and will replace 
  the latter in a future release
- **StoredModelConvertible** now adds the id constant to the beginning of the resulting model
- **DataInserted** trait now extends **Indexed**, providing the `.index` property

## v1.7.1 - 12.5.2021
This update focuses on utility features around SQL queries, especially on iterative, 
sequential queries that target very large data sets. 
This update also contains an important bugfix concerning `Result.updatedRowCount`.
### New Features
- Added **DataInserted** trait to skip the repetitions coding of `.insert(...)` methods
- Added **QueryIterator** class for easy **Limit** + **Offset** queries
  - Added `.iterator(SqlSegment, Int)` and `.rowIterator(SqlSegment, Int)` to **Connection**
  - Added `.iterator` and `.orderedIterator(OrderBy)` to **ManyModelAccess**
  - Added `.iterator` to **ManyIdAccess**
- Inserts can now generate warnings or errors when attempting to insert values that don't belong to a table
  - Specify `ErrorHandling.insertClipPrinciple` in order to utilize this feature
### New Methods
- **Condition**.type
  - `.and(Seq[Condition])` and `.or(Seq[Condition])` that combine multiple conditions together
- **Delete**.type
  - `.apply(Table)` (new variation to support combination with **Limit**)
  - `.inParts(Table, Int, Option[Condition])` for deleting very large amounts of rows
### Fixes
- `.updatedRowCount` in **Result** is now set correctly within `connection.apply(...)` (was broken previously)
- If a database query returns multiple result sets, they are now correctly combined 
  (previously only the first result was read)

## v1.7 - 17.4.2021
This update focuses on the **Access** classes as well as database creation / management.
### Breaking Changes
- **ModelAccess** now requires three type parameters instead of two, to support value accessing
- **ManyIdAccess** no longer provides implicit access to `.all` - this may be re-added later, however
- Changed **IndexedAccess** to **Indexed** since the generic type parameter made it cumbersome to use this trait
### Deprecations
- Deprecated **UniqueAccess**. **UniqueModelAccess** and **UniqueIdAccess** are now favored.
### New Features
- Added easier value access methods to **ModelAccess**
- Added **DistinctModelAccess** and **UniqueModelAccess** utility traits, 
  which allow read and write access to a distinct set of models / values
### New Methods
- **Connection**
  - `.createDatabase(...)`
- **ModelAccess**
  - `.delete()`, which deletes all accessible rows in the primary table
- **SingleIdAccess**
  - `.min` and `.max`
- **SingleModelAccess**
  - `.findColumn(...)` and `.findAttribute(...)`
- **Update**.type
  - `.columns(...)`
  - `.apply(SqlTarget, Column, Value)` which updates the value of an individual column
### Fixes
- Zero row inserts are ignored and now return an empty result without interacting with the database
### Other Changes
- `Connection.dropDatabase(...)` now accepts a parameter `checkIfExists: Boolean` (true by default)
- `.apply(...)` in **Insert**, which accepted multiple models, now accepts **Seq** instead of just **Vector**
- `.in(...)` in **ConditionElement** now transforms the condition into *FALSE* or equals condition when 
  there are 0 or 1 items in the set.
  - However, the method now requires **Iterable** instead of **IterableOnce**

## v1.6
### Scala
- Module is now based on Scala v2.13.3
### Breaking Changes
- Renamed multiple factory traits:
    - StorableFactory -> FromRowModelFactory
    - StorableFactoryWithValidation -> FromValidatedRowModelFactory
    - LinkedStorableFactory -> LinkedFactory
    - MultiLinkedStorableFactory -> MultiLinkedFactory
    - RowFactoryWithTimestamps -> FromRowFactoryWithTimestamps
- Added a new abstract property joinType to FromResultFactory. This will have to be defined in sub-classes.
    - FromRowModelFactory, LinkedFactory, PossiblyLinkedFactory and PossiblyMultiLinkedFactory 
    already specify this property. 
- Storable.toUpdateStatement and .updateWhere now take an optional SqlTarget as the first parameter. 
This allows you to use these update methods in updates that require joins.
- RowFactory.foreach renamed to foreachWhere
- Moved exists method from UniqueAccess to ModelAccess
- ClearOldData now accepts DataDeletionRules as parameters for more readable and easier configuration
### New Features
- Added PossiblyLinkedFactory and PossiblyMultiLinkedFactory to support situations where there is a 
possibility of 0 linked items.
- Added RowModelAccess, SingleRowModel access and ManyRowModelAccess for FromRowFactory -utilizing 
access classes
- Added .existsDatabaseWithName(String) and .existsTableWithName(String, String) to Connection
- Added database dropping feature to Connection
- Added Count sql statement support
### New Methods
- Condition object now contains .alwaysTrue and .alwaysFalse properties
### Other Changes
- Changed mergeCondition(...) methods in Accessor from protected to public
- Accessor.mergeCondition(...) now accepts a Storable instance that will automatically be converted to a condition
- ConditionElement.in(Iterable) now returns a "FALSE" statement when specified set is empty
- Non-table data may now be read from Rows

## v1.5
### Major Changes
- Module is now based on Scala **v2.13.1** and no longer Scala 2.12.18
### Fixes
- UniqueAccess and ManyAccess implicit auto-access was not marked as implicit previously - fixed
- Bugfixes in ClearOldData
### Deprecations
- **UniqueAccess.get** was replaced with **UniqueAccess.pull**
### New Feature Prototypes
- **ClearOldData** -class added for time and condition based deletion of table data 
### New Methods
- References
    - tablesAffectedBy(Table)
    - referenceTree(Table)
- UniqueAccess
    - pull
- Storable
    - updateWhere(...)
### Small Changes
- Exceptions thrown when trying to access a non-existing property or column in a table now have more informative 
messages
