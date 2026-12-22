export interface Patterns {
    @expect.pattern '^abc$'
    whole?: string
    @expect.pattern '^abc$', 'm'
    lines?: string
    @expect.pattern '^.$'
    unit?: string
    @expect.pattern '^.$', 'u'
    point?: string
    @expect.pattern '^\s*$'
    space?: string
    @expect.pattern '^[^\s@]+$'
    notSpace?: string
    @expect.pattern '\bc\b|\b-'
    word?: string
    @expect.pattern '^[a-z&&[^b]]*$'
    brackets?: string
    @expect.pattern '^[^]$'
    any?: string
    @expect.pattern 'k', 'i'
    kelvin?: string
    @expect.pattern 'k', 'iu'
    kelvinUnicode?: string
    @expect.pattern '\u00c9T\xC9', 'i'
    accents?: string
    @expect.pattern '(?<first>a)|{|a{1,2}b{,3}'
    odd?: string
    @expect.pattern '^\p{Lu}+$', 'u'
    upper?: string
    @expect.pattern 'a', 'y'
    sticky?: string
    @expect.pattern '^[\w-]+$'
    @expect.pattern '[a-z]$', 'i', 'Ends with a letter'
    two?: string
    @expect.pattern '^a.c$', 's'
    dotAll?: string
    @expect.pattern '^[\S]+$'
    solid?: string
}
