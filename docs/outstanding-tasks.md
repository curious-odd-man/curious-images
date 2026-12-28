# Performance review

Conduct performance review and suggest improvements for usability and performance.
Create an md files with recommendations.
Also look at UI UX fixes that may be necessary.


# Performance monitoring.

I'd like to have performance monitoring built in.
- DB queries
- screen load times
- processing statistics
- anything else?

I was thinking about micrometer metrics, but I'm not sure how is best to do that, given that this is the UI app, and I don't want to expose metrics outside.
I see 2 approaches:
1. expose metrics in logs
2. save metrics into a database and make them visible/exportable in app.

But i'm open to suggestions how is the best to keep track of this even in prod.