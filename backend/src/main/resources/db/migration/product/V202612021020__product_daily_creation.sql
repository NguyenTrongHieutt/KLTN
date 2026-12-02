-- AD-34, R80 (Story 26.1): the day's limit on new Products, which is now the brake on posting a Job. Counting the
-- product.product rows of the day let a Customer delete a Draft and create another without end, since a Product's
-- deletion removes its row. One row per Customer holds the count of the Vietnam day; it is raised in the transaction
-- that creates the Product, so a refused or failed Draft counts nothing, and two requests at once cannot both pass.
-- The row is the Customer's only one: the first Product of a later day replaces its day and starts the count again.
-- Personal data: the account's ID with a count; removed at the account's erasure (ProductPersonalData).
CREATE TABLE product.daily_creation (
    customer_account_id UUID    NOT NULL,
    day                 DATE    NOT NULL,
    created             INTEGER NOT NULL CHECK (created > 0),
    PRIMARY KEY (customer_account_id)
);

GRANT SELECT, INSERT, UPDATE, DELETE ON product.daily_creation TO ${runtime_role};
